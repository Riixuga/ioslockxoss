package com.miko.ioslock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

class MainHook : IXposedHookLoadPackage {

    companion object {
        const val GEAR_KEY = "key_switch_gear_to_small"
        const val MODULE_PKG = "com.miko.ioslock"
        const val RESTART_ACTION = "com.miko.ioslock.RESTART_SYSTEMUI"
        const val RESET_UI_LABEL = "Reset UI"

        // v0.58: karet pil dibuat kecil (hanya geser sedikit) dan peregangannya lebih ringan
        // PILL_PULL_DP = jarak tarik maksimum (dp), PILL_PULL_STRETCH = peregangan pil saat ditarik
        const val PILL_PULL_DP = 10f
        const val PILL_PULL_STRETCH = 0.06f

        // v0.61: iOS stack style punya 4 keadaan. Jarak geser (dp) untuk tahap keadaan 2 -> 3
        const val STAGE_MID_DP = 100f
        // v0.69: tipe tata letak dan konstanta gaya tumpukan ada di StackAnimCore.kt, dan setiap
        // gaya punya file animasinya sendiri: Stack1Animation.kt, Stack2Animation.kt,
        // OriginalStackAnimation.kt

        // jenis geser karet pada pil
        const val RUBBER_NONE = 0
        const val RUBBER_H = 1   // horizontal: satu halaman, atau sudah di ujung halaman
        const val RUBBER_V = 2   // ke bawah
    }

    private val tag = "[IOSLock]"
    private val lastLog = ConcurrentHashMap<String, Long>()
    private val lastMsg = ConcurrentHashMap<String, String>()
    private val dumped = ConcurrentHashMap.newKeySet<String>()

    // kata kunci notifikasi yang BUKAN media player (record layar, screenshot, dll.)
    private val recordHints = listOf("record", "screenrec", "capture")

    // lazy: objek dibuat saat proses di-fork dari zygote, main looper belum ada
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile private var stackRef: WeakReference<View>? = null

    // 0 = SHADE, 1 = KEYGUARD, 2 = SHADE_LOCKED, -1 = belum diketahui
    @Volatile private var barState = -1

    // posisi asli tiap kartu: [dasarY, tulisY, dasarZ, tulisZ, tulisX]
    private val rowState = WeakHashMap<View, FloatArray>()

    // mode stabil: tinggi terakhir yang valid per kartu, dan waktu terakhir kartu terlihat
    private val hCache = WeakHashMap<View, Float>()
    private val seenAt = WeakHashMap<View, Long>()
    private var lastCardN = -1

    // daftar kartu terakhir yang sudah dikonfirmasi (dipakai saat jumlah kartu berubah sesaat)
    private val heldRefs = ArrayList<WeakReference<View>>()

    private fun keepCards(cards: List<Pair<View, Float>>) {
        var same = heldRefs.size == cards.size
        if (same) {
            for (i in cards.indices) if (heldRefs[i].get() !== cards[i].first) { same = false; break }
        }
        if (same) return
        heldRefs.clear()
        for (p in cards) heldRefs.add(WeakReference(p.first))
    }

    private fun heldCards(g: ViewGroup): ArrayList<Pair<View, Float>> {
        val out = ArrayList<Pair<View, Float>>()
        for (r in heldRefs) {
            val c = r.get() ?: continue
            if (c.parent !== g || c.visibility == View.GONE) continue
            if (c.visibility != View.VISIBLE) c.visibility = View.VISIBLE
            out.add(Pair(c, baseOfY(c)))
        }
        return out
    }

    // kandidat tinggi baru per kartu: nilai baru hanya dipakai kalau bertahan
    private class HCand(var v: Float, var t: Long)
    private val hCand = WeakHashMap<View, HCand>()

    // dock sedang terlihat (a > 0.02): tinggi kartu dikunci selama terlihat
    @Volatile private var stackOpen = false
    // urutan kartu yang dipakai selama dock terlihat
    private val slotOf = WeakHashMap<View, Int>()
    private var pendCardN = -1
    private var pendCardNAt = 0L

    // clip asli view induk stack: [clipChildren, clipToPadding]
    private val clipOrig = WeakHashMap<ViewGroup, BooleanArray>()

    private var drawHookView: WeakReference<View>? = null
    private var drawVto: WeakReference<ViewTreeObserver>? = null
    private val drawListener = ViewTreeObserver.OnPreDrawListener {
        if (Config.verbose) {
            val sv0 = stackRef?.get()
            logT("pre", "applied=$applied bar=$barState p=${"%.2f".format(progress)} solo=$soloMedia a=${sv0?.alpha} v=${sv0?.visibility}", discrete = true)
        }
        if (applied && !screenOff) applyState()
        true
    }

    // kontrol setting gear jam wallpaper
    @Volatile private var ownWrite = false
    @Volatile private var sysGearValue = ""
    private var lastGearWritten: String? = null

    // layar mati / layar PIN
    @Volatile private var screenOff = false
    @Volatile private var bouncerHook = false
    private var bouncerScan = false
    private var lastBouncerScan = 0L
    private var receiverRegistered = false

    // teks Notification Center dan teks jumlah di dalam pil
    private var labelCenter: TextView? = null
    private var labelCount: TextView? = null

    // pil kaca di belakang teks "N Notifications"
    private var pill: PillView? = null
    // ujung pil yang menunjuk ke tumpukan notifikasi
    private var pillBlur: Drawable? = null
    private var pillBlurTries = 0
    private var pillCreatedAt = 0L
    private var pillLastBlur = -1
    private var pillLastTint = -1
    private var pillLastRad = -1f
    private var tranView: Any? = null
    private var pillXosBlur: WeakReference<View>? = null
    private var pillXosTries = 0
    // geometri pil diam dalam piksel layar: [left, top, lebar, tinggi]
    private var pillGeo = FloatArray(4)
    private var lastCount = 0

    // karet pil: geser pil (px, sudah dikaret) saat ditarik ke bawah atau melewati ujung halaman
    private var pillPullX = 0f
    private var pillPullY = 0f
    private var pillRubber = RUBBER_NONE
    private var pillPullAnim: ValueAnimator? = null

    // AOD (always-on display)
    @Volatile private var aod = false

    // halaman mini media player di pil (0 = jumlah notifikasi, 1 = media)
    @Volatile private var pillMediaT = 0f
    private var pillMediaAnim: ValueAnimator? = null
    private var pillMediaTarget = 0f
    private var pillTouch = false
    private var pillTaken = false
    private var seekTouchActive = false
    private var seekTargetView: View? = null
    private var pillInRect = false
    private var pillStartX = 0f
    private var pillStartT = 0f
    private var pillDownAt = 0L
    private var pillMoved = false
    private var mediaRowRef: WeakReference<View>? = null
    private var hiddenMediaRef: WeakReference<View>? = null
    private var mediaScanAt = 0L
    private var mediaAvailable = false
    private var mediaTitle = ""
    private var mediaText = ""
    private var mediaArtBmp: Bitmap? = null
    private var mediaArtKey = ""
    private var mediaArtFailAt = 0L
    private var dimBroken = false

    // Album Art Wallpaper mode
    @Volatile private var albumWallpaperMode = false
    private var albumWallpaperAnim: ValueAnimator? = null
    private var albumWallpaperContainer: WeakReference<ViewGroup>? = null
    private var panelRef: WeakReference<Any>? = null
    private var albumBgView: View? = null
    private var albumCoverView: ImageView? = null
    private var albumOriginalCover: WeakReference<ImageView>? = null
    private var albumOriginalAlpha = 1f
    private var albumBgColorKey: String = ""
    private var albumCoverAnim: ValueAnimator? = null
    private var albumClockView: WeakReference<View>? = null
    private var albumClockElevation = -1f
    private var albumCoverHost: WeakReference<FrameLayout>? = null
    private var albumPrepDone = false
    private var albumReattachAt = 0L
    private var albumClickIv: WeakReference<ImageView>? = null
    private val albumElevSaved = HashMap<View, Float>()
    private val albumHiddenWallpapers = ArrayList<View>()
    private val albumTransparentViews = WeakHashMap<View, Drawable?>()

    // mode media saja (keadaan 2B)
    private var soloMedia = false
    private var soloBlock = false
    private var soloDownX = 0f
    private var soloDownY = 0f
    private var soloCardRef: WeakReference<View>? = null
    @Volatile private var soloOpenT = 0f
    private var soloAnim: ValueAnimator? = null
    private var soloMissAt = 0L

    // fling scroll keadaan 3
    private var scrollAnimator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null

    // progress: 0..1 = kartu muncul (keadaan 1 -> 2), 1..2 = naik (keadaan 2 -> 3)
    @Volatile private var progress = 0f
    private var downX = 0f
    private var downY = 0f
    private var startY = 0f
    private var baseProgress = 0f
    private var tracking = false
    private var taken = false
    private var applied = false
    private var animator: ValueAnimator? = null
    private var lastSnapTarget = -1f

    // pengaman gestur menggantung
    private var lastTouchAt = 0L
    private val touchWatch = Runnable { watchdog() }

    // karet di ujung daftar (px, + = didorong naik), dipakai efek pepat untuk daftar scrollable maupun tidak
    @Volatile private var overPx = 0f
    private var overAnim: ValueAnimator? = null
    // menutup sedang berjalan, pil akan diberi goyang cair saat muncul kembali
    private var pillWobPending = false

    // efek jelly
    @Volatile private var jellyV = 0f
    private var jellyLastP = 0f
    private var jellyLastT = 0L

    // kartu non-baris (record layar / flashlight): [waktu, 0/1]
    private val extraCache = WeakHashMap<View, LongArray>()

    // fade in kartu: [alpha asli, alpha terakhir yang dipasang, 1 = kita yang menyembunyikan]
    private val fadeState = WeakHashMap<View, FloatArray>()

    // scroll daftar keadaan 3 dan slider
    @Volatile private var scrollY = 0f
    @Volatile private var scrollMaxPx = 0f
    private var baseScroll = 0f
    private var slider: SliderView? = null
    private var sliderDrag = false
    private var sliderTrackTop = 0f
    private var sliderTrackH = 0f
    private var sliderThumbH = 0f
    private var sliderOn = false
    @Volatile private var sliderPoke = false
    private var lastScrollSeen = 0f
    private val sliderHideRunnable = Runnable { fadeSlider(false) }

    // fade atas daftar (mask)
    @Volatile private var maskOn = false
    @Volatile private var maskLine = 0f
    @Volatile private var maskFade = 0f
    @Volatile private var maskStrength = 0f
    private var maskHooked = false
    @Volatile private var maskReady = false
    private val maskSolid = Paint().apply {
        color = Color.BLACK
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private val maskGrad = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }

    // dim wallpaper keadaan 3
    private var dimView: View? = null

    // batas jumlah notifikasi
    private var limitFieldsCls: Class<*>? = null
    private var limitFields: List<java.lang.reflect.Field> = emptyList()
    private var lastChildDump = 0L

    // tombol Reset UI di menu power
    private val pwrTag = "ioslock_reset_ui"
    private var powerWordsCache: Pair<Set<String>, Set<String>>? = null

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "com.android.systemui") return
        val cl = lpparam.classLoader
        log("v0.68 loaded into SystemUI")

        val clockHelper = "com.transsion.keyguard.clock.KeyguardClockHelper"
        val clockInteractor = "com.transsion.keyguard.clock.domain.interactor.KeyguardClockInteractor"
        val panel = "com.android.systemui.shade.TrNotificationPanelViewController"
        val stack = "com.android.systemui.statusbar.notification.stack.TrNotificationStackScrollLayoutController"
        val shadeWindow = "com.android.systemui.shade.NotificationShadeWindowView"
        val stateCtl = "com.android.systemui.statusbar.StatusBarStateControllerImpl"
        val bouncer = "com.android.systemui.keyguard.domain.interactor.PrimaryBouncerInteractor"

        // Setting gear jam wallpaper: ganti nilai yang ditulis System UI
        hook(cl, "android.provider.Settings\$Secure", "putStringForUser", before = { p ->
            val name = p.args.getOrNull(1)?.toString() ?: return@hook
            if (name != GEAR_KEY) return@hook
            val sysVal = p.args.getOrNull(2)?.toString() ?: ""
            if (!ownWrite) sysGearValue = sysVal
            val forced = if (!ownWrite && shouldForceGear()) desiredGear() else null
            logT("GEARSET", "sys=$sysVal forced=$forced own=$ownWrite progress=$progress state=$barState", discrete = true)
            if (forced != null) p.args[2] = forced
        })

        hook(cl, clockInteractor, "switchClockGear", before = { p ->
            logT("switchClockGear", "args=${p.args.toList()} progress=$progress state=$barState", discrete = true)
        })

        // Layar menyala / mati: progres swipe lama tidak boleh tersisa
        hook(cl, clockHelper, "powerModeChanged", after = {
            animator?.cancel()
            soloAnim?.cancel()
            soloMedia = false
            soloCardRef = null
            soloOpenT = 0f
            velocityTracker?.recycle()
            velocityTracker = null
            pillTouch = false
            pillTaken = false
            clearPillPull()
            tracking = false
            taken = false
            progress = 0f
            scrollY = 0f
            bouncerHook = false
            lastGearWritten = null
            albumWallpaperMode = false
            albumWallpaperAnim?.cancel()
            hideAlbumWallpaper()
            restoreAlbumCover()
            restoreAlbumTransparent()
            applyState()
        })

        // AOD: pil dan label memudar keluar
        val aodService = "com.transsion.aod.DozeService"
        hook(cl, aodService, "showAodUi", after = { setAod(true) })
        hook(cl, aodService, "hideAodUi", after = { setAod(false) })
        hook(cl, aodService, "onDreamingStarted", after = { setAod(true) })
        hook(cl, aodService, "onDreamingStopped", after = { setAod(false) })

        // Layar PIN (bouncer)
        hook(cl, bouncer, "show", after = { bouncerHook = true; logT("bouncerHook", "show", discrete = true); applyState() })
        hook(cl, bouncer, "onFullyShown", after = { bouncerHook = true; applyState() })
        hook(cl, bouncer, "hide", after = { bouncerHook = false; logT("bouncerHook", "hide", discrete = true); applyState() })
        hook(cl, bouncer, "onFullyHidden", after = { bouncerHook = false; applyState() })

        hook(cl, panel, "positionClockAndNotifications", after = { p ->
            try { panelRef = WeakReference(p.thisObject) } catch (_: Throwable) { }
            applyState()
        })

        // Pengaman crash System UI (lihat object Guard)
        hook(cl, "android.app.Application", "onCreate", after = { p ->
            val app = p.thisObject as? Context
            if (app != null && app.packageName == "com.android.systemui") Guard.init(app)
        })

        // Listener pre-draw kita harus paling akhir
        hook(cl, "android.view.ViewTreeObserver", "addOnPreDrawListener", after = { p ->
            val l = p.args.getOrNull(0) ?: return@hook
            if (l === drawListener) return@hook
            val vto = p.thisObject as? ViewTreeObserver ?: return@hook
            if (drawVto?.get() !== vto || !vto.isAlive) return@hook
            vto.removeOnPreDrawListener(drawListener)
            vto.addOnPreDrawListener(drawListener)
            once("lastOrder") { log("listener pre-draw dipindah ke urutan terakhir") }
        })
        for (c in listOf(
            "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
            "com.android.systemui.statusbar.notification.stack.TrNotificationStackScrollLayout"
        )) {
            hook(cl, c, "updateChildren", after = { if (applied && !screenOff) applyState() })
        }

        // Buka batas jumlah notifikasi yang ditampilkan di lockscreen
        val limitSetters = listOf(
            "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
            "com.android.systemui.statusbar.notification.stack.TrNotificationStackScrollLayout",
            "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayoutController",
            stack,
            "com.android.systemui.statusbar.notification.stack.AmbientState"
        )
        for (c in limitSetters) {
            hook(cl, c, "setMaxDisplayedNotifications", before = { p ->
                if (shouldUnlimit() && p.args.isNotEmpty() && p.args[0] is Int) {
                    p.args[0] = 99
                }
            })
        }
        hook(cl, "com.android.systemui.statusbar.notification.stack.NotificationStackSizeCalculator",
            "computeMaxKeyguardNotifications", after = { p ->
                if (shouldUnlimit() && p.result is Int) {
                    p.result = 99
                }
            })

        // State status bar: hanya ambil alih saat KEYGUARD
        hook(cl, stateCtl, "setState", after = { p ->
            val s = p.args.getOrNull(0) as? Int ?: return@hook
            if (s == 1 && barState != 1) {
                animator?.cancel()
                soloAnim?.cancel()
                clearSolo()
                progress = 0f
                scrollY = 0f
                bouncerHook = false
                lastGearWritten = null
            }
            barState = s
            if (s != 1) {
                clearMask(stackRef?.get())
                if (albumWallpaperMode) {
                    albumWallpaperMode = false
                    albumWallpaperAnim?.cancel()
                    hideAlbumWallpaper()
                    restoreAlbumCover()
                    restoreAlbumTransparent()
                }
            }
            logT("barState", "state=$s", discrete = true)
            applyState()
        })

        // Ambil View stack notifikasi dari controller-nya
        hook(cl, stack, "updateVisibility", after = { p ->
            val v = try {
                XposedHelpers.getObjectField(p.thisObject, "mView") as? View
            } catch (t: Throwable) { null }
            if (v != null) stackRef = WeakReference(v)
        })

        // Tangkap sentuhan di window shade
        hook(cl, shadeWindow, "dispatchTouchEvent", before = { p -> handleTouch(p) })

        // Seek bar media player: paksa parent tidak mencuri geseran (drag to seek) pada setiap seek bar,
        // termasuk di window/host lain, agar swipe seek berfungsi meski modul aktif.
        hook(cl, "android.widget.AbsSeekBar", "onTouchEvent", before = { p ->
            val v = p.thisObject as? View ?: return@hook
            val ev = p.args.getOrNull(0) as? MotionEvent ?: return@hook
            val idName = try { if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else "" } catch (_: Throwable) { "" }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    // tandai modul agar tidak mencuri geseran seek bar (bypass gestur)
                    seekTouchActive = true
                    seekTargetView = v
                    var pp: ViewParent? = v.parent
                    while (pp != null) {
                        try { pp.requestDisallowInterceptTouchEvent(true) } catch (_: Throwable) { }
                        pp = pp.parent
                    }
                    logT("seekAbs", "${v.javaClass.simpleName}#${idName} a=${ev.actionMasked}", discrete = true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    seekTouchActive = false
                    seekTargetView = null
                }
            }
        })

        // Menu power: tombol "Reset UI" ditambahkan bila ada "Power Off" + "Restart"
        hook(cl, "android.view.WindowManagerGlobal", "addView", after = { p ->
            val v = p.args.getOrNull(0) as? View ?: return@hook
            if (Config.powerBtn) schedulePowerScan(v)
        })
    }

    // ---- layar mati ----

    private fun ensureReceiver(ctx: Context) {
        if (receiverRegistered) return
        receiverRegistered = true
        try {
            val f = IntentFilter()
            f.addAction(Intent.ACTION_SCREEN_OFF)
            f.addAction(Intent.ACTION_SCREEN_ON)
            ctx.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    try {
                        when (i?.action) {
                            Intent.ACTION_SCREEN_OFF -> {
                                screenOff = true
                                animator?.cancel()
                                soloAnim?.cancel()
                                soloMedia = false
                                soloCardRef = null
                                soloOpenT = 0f
                                pillTouch = false
                                pillTaken = false
                                clearPillPull()
                                tracking = false
                                taken = false
                                progress = 0f
                                scrollY = 0f
                                bouncerHook = false
                                lastGearWritten = null
                                albumWallpaperMode = false
                                albumWallpaperAnim?.cancel()
                                hideAlbumWallpaper()
                                restoreAlbumCover()
                                restoreAlbumTransparent()
                                hideDim()
                                hideLabels(fadePill = true)
                            }
                            Intent.ACTION_SCREEN_ON -> {
                                screenOff = false
                                applyState()
                            }
                        }
                    } catch (t: Throwable) { }
                }
            }, f)
        } catch (t: Throwable) {
            once("recvFail") { log("receiver gagal: $t") }
        }
    }

    // ---- layar PIN ----

    private fun isBouncerView(v: View): Boolean {
        val n = v.javaClass.name
        val id = idName(v)
        val hit = n.contains("KeyguardSecurityContainer") || n.contains("KeyguardBouncer") ||
            id.contains("bouncer", true) || id == "keyguard_security_container"
        return hit && v.isShown && v.height > 300 && v.alpha > 0.05f
    }

    private fun scanBouncer(root: View): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastBouncerScan < 150) return bouncerScan
        lastBouncerScan = now
        val found = ArrayList<View>()
        findViews(root.rootView, 0, found) { isBouncerView(it) }
        val hit = found.isNotEmpty()
        if (hit != bouncerScan) {
            bouncerScan = hit
            log("bouncer scan=$hit " + (found.firstOrNull()?.let { it.javaClass.simpleName + "#" + idName(it) } ?: ""))
        }
        return hit
    }

    private fun labelsBlocked(root: View): Boolean {
        val pm = root.context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val interactive = pm?.isInteractive ?: true
        return aod || screenOff || !interactive || bouncerHook || scanBouncer(root)
    }

    // AOD masuk/keluar: reset gestur dan sembunyikan pil dengan fade
    private fun setAod(on: Boolean) {
        if (aod == on) return
        aod = on
        logT("aod", "aod=$on", discrete = true)
        animator?.cancel()
        soloAnim?.cancel()
        finishPillAnim()
        scrollAnimator?.cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        tracking = false
        taken = false
        pillTouch = false
        pillTaken = false
        clearPillPull()
        if (on) {
            progress = 0f
            scrollY = 0f
            soloMedia = false
            soloCardRef = null
            soloOpenT = 0f
            albumWallpaperMode = false
            albumWallpaperAnim?.cancel()
            hideAlbumWallpaper()
            restoreAlbumCover()
            restoreAlbumTransparent()
            hideDim()
            hideLabels(fadePill = true)
        } else {
            applyState()
        }
    }

    // ---- setting gear ----

    private fun shouldForceGear(): Boolean = Config.gesture && Config.gearForce && (barState == 1 || albumWallpaperMode)

    private fun shouldUnlimit(): Boolean = Config.gesture && Config.unlimit && onKeyguardState()

    // "1" = jam biasa (kecil), "0" = jam tinggi
    private fun desiredGear(): String {
    if (albumWallpaperMode) return "1"
    val gq = if (fourState()) progress - 2f else qOf(progress)
    return if (gq >= Config.gearAt) "1" else "0"
}

    private fun ensureGear(ctx: Context) {
        if (!Config.gearForce) return
        val want = desiredGear()
        if (lastGearWritten == want) return
        lastGearWritten = want
        try {
            ownWrite = true
            Settings.Secure.putInt(ctx.contentResolver, GEAR_KEY, want.toInt())
        } catch (t: Throwable) {
            once("gearWriteFail") { log("tulis gear gagal: $t") }
        } finally {
            ownWrite = false
        }
    }

    private fun restoreGear(ctx: Context?) {
        if (lastGearWritten == null) return
        lastGearWritten = null
        val sys = sysGearValue.toIntOrNull() ?: return
        if (ctx == null) return
        try {
            ownWrite = true
            Settings.Secure.putInt(ctx.contentResolver, GEAR_KEY, sys)
        } catch (t: Throwable) {
            once("gearRestoreFail") { log("pulihkan gear gagal: $t") }
        } finally {
            ownWrite = false
        }
    }

    // ---- utilitas ----

    private fun isLocked(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true
    } catch (t: Throwable) { false }

    private fun onKeyguardState(): Boolean = barState == 1 || barState == -1

    private fun findStack(root: View) {
        val sv = stackRef?.get()
        if (sv != null && sv.isAttachedToWindow) return
        val found = ArrayList<View>()
        findViews(root.rootView, 0, found) { idName(it) == "notification_stack_scroller" }
        val first = found.firstOrNull()
        if (first != null) stackRef = WeakReference(first)
    }

    private fun findViews(v: View, depth: Int, out: MutableList<View>, pred: (View) -> Boolean) {
        if (depth > 14 || out.size > 8) return
        if (pred(v)) out.add(v)
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findViews(v.getChildAt(i), depth + 1, out, pred)
        }
    }

    private fun hasCards(): Boolean {
        val g = stackRef?.get() as? ViewGroup ?: return false
        for (i in 0 until g.childCount) {
            if (isLaidOut(g.getChildAt(i))) return true
        }
        // hanya ada media player: pil media tetap boleh disentuh
        return Config.splitMedia && mediaAvailable
    }

    // Apakah ada halaman lain untuk digeser (jumlah <-> media), dihitung langsung dari stack
    private fun pagesAvailable(): Boolean {
        if (mediaAvailable && lastCount > 0) return true
        val g = stackRef?.get() as? ViewGroup ?: return false
        return try {
            val mr = refreshMedia(g)
            if (mr == null) {
                false
            } else {
                val c = notifCount(g, if (Config.splitMedia) mr else null)
                if (c > 0) lastCount = c
                c > 0
            }
        } catch (t: Throwable) {
            false
        }
    }

    // kartu sungguhan di stack: baris notifikasi, atau kartu non-baris milik sistem yang berisi teks
    private fun isCard(c: View): Boolean {
        val n = c.javaClass.name
        if (n.contains("Footer") || n.contains("SectionHeader") || n.contains("EmptyShade") ||
            n.contains("Spacer") || n.contains("Shelf")) {
            return false
        }
        if (!Config.splitMedia && n.contains("MediaContainer")) return true
        if (n.contains("MediaContainer") || n.contains("MediaCarousel")) return false
        if (n.contains("ExpandableNotif") || n.contains("NotificationRow")) return true
        return isExtraCard(c)
    }

    // kartu non-baris (record layar / flashlight): selebar >= 160dp, setinggi >= 36dp, punya teks terlihat
    private fun isExtraCard(c: View): Boolean {
        if (!Config.extraCards) return false
        val g = c as? ViewGroup ?: return false
        val now = SystemClock.uptimeMillis()
        val ch = extraCache[c]
        if (ch != null && now - ch[0] < 250L) return ch[1] == 1L
        val n = c.javaClass.name
        val d = c.resources.displayMetrics.density
        var ok = Config.extraClass.any { n.contains(it, true) }
        if (!ok) {
            ok = c.visibility != View.GONE && c.width >= 160f * d && c.height >= 36f * d &&
                findChild(c, 8) { it is TextView && it.visibility == View.VISIBLE && !it.text.isNullOrBlank() } != null
        }
        extraCache[c] = longArrayOf(now, if (ok) 1L else 0L)
        if (ok) once("extra:$n") { log("extra card: $n ${c.width}x${c.height} kids=${g.childCount}") }
        return ok
    }

    private fun alive(c: View): Boolean = c.visibility != View.GONE && c.width > 0 && c.height > 0

    // tinggi kartu mentah (getActualHeight bila tersedia)
    private val noActualH = ConcurrentHashMap.newKeySet<Class<*>>()
    private fun rawH(c: View): Float {
        val cls = c.javaClass
        if (!noActualH.contains(cls)) {
            try {
                val v = XposedHelpers.callMethod(c, "getActualHeight") as? Int
                if (v != null && v > 0) return v.coerceAtMost(c.height).toFloat()
            } catch (t: Throwable) { noActualH.add(cls) }
        }
        return c.height.toFloat()
    }

    // tinggi kartu untuk tata letak: nilai baru hanya dipakai kalau bertahan >= 250 ms
    private fun visH(c: View): Float {
        val raw = rawH(c)
        if (!Config.stable) return raw
        if (c === mediaRowRef?.get() || c === soloCardRef?.get()) {
            if (raw > 0f) {
                hCache[c] = raw
                return raw
            }
            return hCache[c] ?: 0f
        }
        val prev = hCache[c]
        if (prev == null || prev <= 0f) {
            if (raw > 0f) hCache[c] = raw
            return raw
        }
        if (raw <= 0f || abs(raw - prev) < 1.5f) {
            hCand.remove(c)
            return prev
        }
        val now = SystemClock.uptimeMillis()
        val cand = hCand[c]
        if (cand == null || abs(cand.v - raw) > 1.5f) {
            hCand[c] = HCand(raw, now)
            return prev
        }
        if (now - cand.t >= 250L) {
            hCand.remove(c)
            hCache[c] = raw
            return raw
        }
        return prev
    }

    private fun recentlySeen(c: View): Boolean {
        if (!Config.stable) return false
        val t = seenAt[c] ?: return false
        return SystemClock.uptimeMillis() - t < 250L
    }

    private fun isReal(c: View): Boolean {
        if (!isCard(c)) return false
        val dp = c.resources.displayMetrics.density
        val cn = c.javaClass.name
        val rowLike = cn.contains("ExpandableNotif") || cn.contains("NotificationRow")
        val grace = recentlySeen(c)
        val swiped = abs(c.translationX) > 0.5f
        val managed = stackOpen && (hCache.containsKey(c) || rowState.containsKey(c))
        if (c.height < (if (rowLike) 56f else 36f) * dp && !grace && !managed) return false
        return sysAlpha(c) > 0.05f || swiped || grace || managed
    }

    private fun isLaidOut(c: View): Boolean {
        val managed = stackOpen && (hCache.containsKey(c) || rowState.containsKey(c))
        val ok = if (managed) c.visibility != View.GONE else alive(c)
        return ok && isReal(c)
    }

    // jumlah notifikasi: grup dihitung per anak, kartu lain = 1
    private fun notifCount(g: ViewGroup, skip: View? = null): Int {
        var n = 0
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c === skip) continue
            if (isLaidOut(c)) {
                var k = 0
                if (c.javaClass.name.contains("ExpandableNotificationRow")) {
                    try {
                        k = (XposedHelpers.callMethod(c, "getNumberOfNotificationChildren") as? Int) ?: 0
                    } catch (t: Throwable) { }
                }
                n += if (k > 0) k else 1
            }
        }
        return n
    }

    // kartu yang ikut ditata, urut dari atas
    private fun collectCards(g: ViewGroup, skip: View? = null): ArrayList<Pair<View, Float>> {
        val shown = ArrayList<Pair<View, Float>>()
        val hidden = ArrayList<View>()
        val now = SystemClock.uptimeMillis()
        val unlimit = shouldUnlimit()
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c === skip) continue
            if (!isLaidOut(c)) continue
            val ours = fadeState[c]?.let { it[2] == 1f } == true
            if (c.visibility == View.VISIBLE || ours) {
                shown.add(Pair(c, baseOfY(c)))
                if (Config.stable) seenAt[c] = now
            } else if (unlimit && abs(c.translationX) < 0.5f) {
                hidden.add(c)
            }
        }
        shown.sortBy { it.second }
        if (hidden.isNotEmpty()) {
            val d = g.resources.displayMetrics.density
            var y = if (shown.isEmpty()) 0f else shown.last().second + visH(shown.last().first) + 8f * d
            for (c in hidden) {
                c.visibility = View.VISIBLE
                shown.add(Pair(c, y))
                y += visH(c) + 8f * d
            }
        }
        if (stackOpen) {
            var extra = 0
            for (p in shown) {
                if (slotOf[p.first] == null) { slotOf[p.first] = 1_000_000 + extra; extra++ }
            }
            shown.sortBy { slotOf[it.first] ?: Int.MAX_VALUE }
        } else {
            for (i in shown.indices) slotOf[shown[i].first] = i
        }
        return shown
    }

    // jaring pengaman: field batas jumlah notifikasi diangkat ke 99
    private fun liftLimit(sv: View) {
        if (!shouldUnlimit()) return
        try {
            if (limitFieldsCls !== sv.javaClass) {
                val list = ArrayList<java.lang.reflect.Field>()
                var c: Class<*>? = sv.javaClass
                while (c != null && c != ViewGroup::class.java) {
                    for (f in c.declaredFields) {
                        if (f.type == Int::class.javaPrimitiveType &&
                            !java.lang.reflect.Modifier.isStatic(f.modifiers) &&
                            (f.name.contains("MaxDisplayedNotifications", true) ||
                                f.name.contains("MaxKeyguardNotifications", true))
                        ) {
                            f.isAccessible = true
                            list.add(f)
                        }
                    }
                    c = c.superclass
                }
                limitFields = list
                limitFieldsCls = sv.javaClass
                log("limit fields: " + list.joinToString { it.declaringClass.simpleName + "." + it.name })
            }
            for (f in limitFields) {
                val cur = f.getInt(sv)
                if (cur in 0..98) {
                    f.setInt(sv, 99)
                    logT("liftLimit", "${f.name} $cur -> 99", discrete = true)
                }
            }
        } catch (t: Throwable) {
            once("liftFail") { log("liftLimit gagal: $t") }
        }
    }

    private fun dumpChildren(g: ViewGroup): String {
        val sb = StringBuilder()
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            sb.append(" #").append(i).append(' ').append(c.javaClass.simpleName.take(18))
                .append(when (c.visibility) { View.VISIBLE -> " V "; View.INVISIBLE -> " I "; else -> " G " })
                .append(c.width).append('x').append(c.height).append('/').append(rawH(c).toInt())
                .append(" tx=").append(c.translationX.toInt())
                .append(" a=").append("%.2f".format(c.alpha))
                .append(" pkg=").append(sbnOf(c)?.packageName?.takeLast(16) ?: "-")
                .append(if (isLaidOut(c)) " ok" else " skip")
        }
        return sb.toString()
    }

    private fun logCardBg(c: View) {
        val sb = StringBuilder()
        fun walk(v: View, depth: Int) {
            if (depth > 3 || sb.length > 900) return
            val bg = v.background
            if (bg != null) {
                sb.append(" [").append(v.javaClass.simpleName).append(':').append(bg.javaClass.name).append(']')
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(c, 0)
        log("cardBg ${c.javaClass.simpleName}:$sb")
    }

    // ---- tahap swipe: 0..1 kartu muncul, 1..2 naik ----

    // v0.61: iOS stack style = 4 keadaan (progress 0..3). Mode lain 3 keadaan (0..2).
    // 0 = pil, 1 = kartu 1 + tumpukan, 2 = tiga kartu + tumpukan, 3 = daftar penuh
    private fun fourState(): Boolean = Config.dockStack2 && Config.stack4State && !soloMedia
    private fun maxProg(): Float = if (fourState()) 3f else 2f
    // v0.68: Stack 1 = iOS 26 (3 keadaan), Stack 2 = iOS 18 (4 keadaan)
    // v0.69: animasi kartu untuk gaya tumpukan yang aktif (file per gaya)
    private fun stackAnimation(): StackAnimation =
        stackAnimationFor(Config.dockStack2 && !soloMedia, Config.stack4State)
    
    private fun aOf(p: Float): Float = min(p, 1f)
    // tahap keadaan 2 -> 3 (hanya 4 keadaan)
    private fun bOf(p: Float): Float = if (fourState()) (p - 1f).coerceIn(0f, 1f) else 1f
    private fun qOf(p: Float): Float =
    if (fourState()) {
        if (p <= 3f) ((p - 1f) / 2f).coerceIn(0f, 1f)
        else (1f + (p - 3f)).coerceIn(1f, 1.06f)
    } else (p - (maxProg() - 1f)).coerceIn(0f, 1.06f)

    private fun progressToDist(p: Float): Float {
    val l1 = Config.rangeDp
    val l2 = Config.stage2Dp
    if (!fourState()) return if (p <= 1f) p * l1 else l1 + (p - 1f) * l2
    val span = STAGE_MID_DP + l2
    return if (p <= 1f) p * l1 else l1 + (p - 1f) * 0.5f * span
}

    private fun distToProgress(d: Float): Float {
    val l1 = Config.rangeDp
    val l2 = Config.stage2Dp
    if (!fourState()) return if (d <= l1) d / l1 else 1f + (d - l1) / l2
    val span = STAGE_MID_DP + l2
    return if (d <= l1) d / l1 else 1f + 2f * (d - l1) / span
}

    // total jarak geser (dp) sampai keadaan terakhir
    private fun totalDistDp(): Float =
        Config.rangeDp + Config.stage2Dp + (if (fourState()) STAGE_MID_DP else 0f)

    // target snap untuk 4 keadaan: keadaan terdekat, fling maju/mundur satu keadaan dari keadaan awal.
    // KECUALI: keadaan 3 (progress 2, "tiga kartu") tidak lagi jadi titik berhenti: scroll dari
    // keadaan 2 (progress 1) langsung masuk ke keadaan 4 (progress 3), jadi titik snap yang valid
    // hanya 0, 1, dan 3 (progress 2 dilewati).
    private fun snapRound4(x: Float): Float {
        val r = round(x).toInt()
        return when (r) {
            0 -> 0f
            1 -> 1f
            2 -> if (x < 2f) 1f else 3f
            else -> 3f
        }.coerceIn(0f, maxProg())
    }
    private fun snapTarget4(base: Float, p: Float, fUp: Boolean, fDown: Boolean): Float {
        val top = maxProg()
        val b = snapRound4(base)
        val rp = snapRound4(p)
        val t = when {
            fUp -> {
                val next = when (b) {
                    0f -> 1f
                    1f -> 3f
                    else -> top
                }
                max(next, rp)
            }
            fDown -> {
                val prev = when (b) {
                    top -> 1f
                    1f -> 0f
                    else -> 0f
                }
                min(prev, rp)
            }
            p < Config.openAt + (if (b < 0.5f) 0f else 0.15f) -> 0f
            else -> rp.coerceIn(1f, top)
        }
        return t.coerceIn(0f, top)
    }

    // ---- sentuhan ----

    private fun handleTouch(p: XC_MethodHook.MethodHookParam) {
        val ev = p.args[0] as? MotionEvent ?: return
        val root = p.thisObject as? View ?: return
        // mode wallpaper album art: tap di mana saja menutup mode
        if (albumWallpaperMode && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val row = mediaRowRef?.get()
            val inside = row != null && pointInView(row, ev.rawX, ev.rawY)
            if (!inside) toggleAlbumWallpaper(false)
        }
        if (!Config.gesture) { if (applied) { progress = 0f; scrollY = 0f; applyState() }; return }
        val dm = root.resources.displayMetrics
        val d = dm.density
        val a = ev.actionMasked

        // sentuhan yang dimulai pada seek bar media player: biarkan System UI menanganinya
        // (agar bisa slide untuk seek), jangan ditelan gestur modul.
        if (a == MotionEvent.ACTION_DOWN) {
            seekTargetView = findSeekBarView(root, ev.rawX, ev.rawY)
            seekTouchActive = seekTargetView != null
            if (seekTouchActive) {
                // cegah parent (shade/stack) mencuri geseran seek bar
                var p: ViewParent? = seekTargetView?.parent
                while (p != null) {
                    try { p.requestDisallowInterceptTouchEvent(true) } catch (_: Throwable) { }
                    p = p.parent
                }
            }
        } else if (a == MotionEvent.ACTION_MOVE && !seekTouchActive && !taken && !pillTaken &&
            !sliderDrag && !soloBlock) {
            seekTargetView = findSeekBarView(root, ev.rawX, ev.rawY)
            seekTouchActive = seekTargetView != null
        }
        if (seekTouchActive) {
            if (a == MotionEvent.ACTION_MOVE) {
                var p: ViewParent? = seekTargetView?.parent
                while (p != null) {
                    try { p.requestDisallowInterceptTouchEvent(true) } catch (_: Throwable) { }
                    p = p.parent
                }
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                seekTouchActive = false
                seekTargetView = null
            }
            return
        }

        lastTouchAt = SystemClock.uptimeMillis()
        if (a == MotionEvent.ACTION_DOWN) {
            armWatchdog()
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            mainHandler.post { settleIfMid() }
        }

        // slider di tepi kanan (keadaan 3)
        if (a == MotionEvent.ACTION_DOWN) {
            sliderDrag = sliderOn && ev.rawX >= dm.widthPixels - 40f * d &&
                ev.rawY >= sliderTrackTop - 16f * d && ev.rawY <= sliderTrackTop + sliderTrackH + 16f * d
            if (sliderDrag) {
                animator?.cancel()
                scrollAnimator?.cancel()
                tracking = false
                taken = false
            }
        }
        if (sliderDrag) {
            when (a) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> dragSlider(ev.rawY)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> sliderDrag = false
            }
            p.result = true
            return
        }

        // media sedang menutup lalu pil disentuh: selesaikan penutupan seketika
        if (a == MotionEvent.ACTION_DOWN && soloMedia && animator?.isRunning == true &&
            lastSnapTarget in 0f..0.01f && progress < 0.5f) {
            animator?.cancel()
            soloAnim?.cancel()
            stopJelly()
            progress = 0f
            clearSolo()
            applyState()
            log("solo media: penutupan diselesaikan karena pil disentuh")
        }

        // mode media saja: geser horizontal ditelan
        if (soloMedia) {
            if (a == MotionEvent.ACTION_DOWN) {
                soloBlock = false
                soloDownX = ev.rawX
                soloDownY = ev.rawY
            } else if (a == MotionEvent.ACTION_MOVE && !soloBlock) {
                val slop = ViewConfiguration.get(root.context).scaledTouchSlop
                val dx = ev.rawX - soloDownX
                val dy = ev.rawY - soloDownY
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.2f) {
                    soloBlock = true
                    cancelNativeTouch(p)
                    log("media: geser kartu diblokir (state B)")
                }
            }
            if (soloBlock) {
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) soloBlock = false
                p.result = true
                return
            }
        }

        if (a == MotionEvent.ACTION_DOWN) {
            animator?.cancel()
            scrollAnimator?.cancel()
            overAnim?.cancel()
            overPx = 0f
            pillWobPending = false
            taken = false
            pillTouch = false
            pillTaken = false
            pillRubber = RUBBER_NONE
            pillMoved = false
            pillInRect = false
            velocityTracker?.recycle()
            velocityTracker = VelocityTracker.obtain()
            velocityTracker?.addMovement(ev)
            downX = ev.rawX
            downY = ev.rawY
            val locked = isLocked(root.context)
            if (locked) {
                findStack(root)
            } else if (applied) {
                progress = 0f
                scrollY = 0f
                applyState()
            }
            logT("touchSeen", "locked=$locked state=$barState stack=${stackRef?.get() != null} cards=${hasCards()}", discrete = true)

            // sentuhan di dalam pil (dengan margin kecil)
            val pg = pillGeo
            val pm = 10f * d
            val inRect = ev.rawX >= pg[0] - pm && ev.rawX <= pg[0] + pg[2] + pm &&
                ev.rawY >= pg[1] - pm && ev.rawY <= pg[1] + pg[3] + pm
            tracking = locked && onKeyguardState() && hasCards() && !bouncerHook && !scanBouncer(root) &&
                (ev.rawY < dm.heightPixels - Config.bottomZoneDp * d || (Config.pillOn && progress < 0.04f && inRect))
            if (tracking && Config.pillOn && (mediaAvailable || lastCount > 0) && !labelsBlocked(root) && progress < 0.04f) {
                val inZone = ev.rawY >= dm.heightPixels * Config.pillZoneTopFrac && ev.rawY <= pg[1] + pg[3] + pm
                if (inRect || inZone) {
                    pillTouch = true
                    pillInRect = inRect
                    pillStartX = ev.rawX
                    pillStartT = pillMediaT
                    pillDownAt = SystemClock.uptimeMillis()
                }
            }
            if (inRect) {
                logT("pilDown", "tracking=$tracking pillTouch=$pillTouch solo=$soloMedia p=${"%.2f".format(progress)} media=$mediaAvailable count=$lastCount t=${"%.2f".format(pillMediaT)}", discrete = true)
            }
            return
        }
        if (!tracking) return

        if (a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_UP) velocityTracker?.addMovement(ev)

        // tentukan jenis geser pada pil. Horizontal tanpa halaman lain = karet. Horizontal dengan dua
        // halaman = pindah halaman. Ke bawah (keadaan 1, tepat di pil) = karet.
        if (pillTouch && !pillTaken && pillRubber == RUBBER_NONE && a == MotionEvent.ACTION_MOVE) {
            val dx = ev.rawX - downX
            val dy = ev.rawY - downY
            val slop = ViewConfiguration.get(root.context).scaledTouchSlop
            if (abs(dx) > slop && abs(dx) > abs(dy) * 1.1f) {
                cancelNativeTouch(p)
                if (pagesAvailable()) {
                    pillTaken = true
                    animator?.cancel()
                    pillMediaAnim?.cancel()
                    scrollAnimator?.cancel()
                    log("pil: slide mini media")
                } else {
                    pillRubber = RUBBER_H
                    log("pil: karet horizontal (satu halaman)")
                }
            } else if (abs(dy) > slop && abs(dy) > abs(dx) * 1.2f) {
                if (dy > 0f && pillInRect && progress < 0.04f) {
                    cancelNativeTouch(p)
                    pillRubber = RUBBER_V
                    log("pil: karet ke bawah")
                } else {
                    pillTouch = false   // swipe ke atas: biarkan gestur notifikasi
                }
            }
            if (abs(dx) > 3f * d || abs(dy) > 3f * d) pillMoved = true
        }

        // karet pil (ditarik ke bawah atau horizontal tanpa halaman lain)
        if (pillRubber != RUBBER_NONE) {
            when (a) {
                MotionEvent.ACTION_MOVE -> {
                    val maxP = PILL_PULL_DP * d
                    pillPullAnim?.cancel()
                    if (pillRubber == RUBBER_H) {
                        pillPullX = rubberSigned(ev.rawX - downX, maxP)
                        pillPullY = 0f
                    } else {
                        pillPullX = 0f
                        pillPullY = rubberSigned(max(ev.rawY - downY, 0f), maxP)
                    }
                    applyState()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val fx = pillPullX
                    val fy = pillPullY
                    pillRubber = RUBBER_NONE
                    pillTouch = false
                    velocityTracker?.recycle()
                    velocityTracker = null
                    springBackPill(fx, fy)
                }
            }
            p.result = true
            return
        }

        // geser pindah halaman pil: jumlah <-> mini media. Melewati ujung halaman = karet
        if (pillTaken) {
            when (a) {
                MotionEvent.ACTION_MOVE -> {
                    pillPullAnim?.cancel()
                    val dx = ev.rawX - pillStartX
                    val refW = max(pillGeo[2], Config.pillMediaDp * d * 0.85f).coerceAtLeast(1f)
                    val raw = pillStartT - dx / refW
                    val clamped = raw.coerceIn(0f, 1f)
                    pillMediaT = clamped
                    val beyond = (raw - clamped) * refW
                    pillPullX = -rubberSigned(beyond, PILL_PULL_DP * d)
                    pillPullY = 0f
                    applyState()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pillTaken = false
                    pillTouch = false
                    val vx = velocityTracker?.let {
                        it.computeCurrentVelocity(1000)
                        it.xVelocity
                    } ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    val fl = 450f * d
                    val t = pillMediaT
                    val target = when {
                        vx < -fl -> 1f
                        vx > fl -> 0f
                        pillStartT >= 0.5f -> if (t <= 0.72f) 0f else 1f
                        else -> if (t >= 0.28f) 1f else 0f
                    }
                    snapPillMedia(target)
                    springBackPill(pillPullX, pillPullY)
                }
            }
            p.result = true
            return
        }

        if (!taken && a == MotionEvent.ACTION_MOVE) {
            val dy = downY - ev.rawY
            val dx = ev.rawX - downX
            val slop = ViewConfiguration.get(root.context).scaledTouchSlop * 0.7f
            val up = dy > slop
            val down = progress > 0f && -dy > slop
            if ((up || down) && abs(dy) > abs(dx) * 1.2f) {
                cancelNativeTouch(p)
                taken = true
                startY = ev.rawY
                baseProgress = progress
                baseScroll = scrollY
                if (up && Config.splitMedia && !soloMedia && progress < 0.04f && pillMediaT >= 0.5f && mediaAvailable) {
                    beginSoloMedia(false)
                }
                log("takeover swipe, base=$baseProgress solo=$soloMedia")
            }
        }

        if (taken) {
            when (a) {
                MotionEvent.ACTION_MOVE -> {
                    val l12 = totalDistDp()
                    val topP = maxProg()
                    val moved = (startY - ev.rawY) / d
                    val dist = progressToDist(baseProgress) + baseScroll / d + moved
                    progress = distToProgress(min(dist, l12).coerceAtLeast(0f)).coerceIn(0f, topP)
                    if (soloMedia) progress = progress.coerceAtMost(1f)
                    val rawS = (dist - l12) * d
                    scrollY = rawS.coerceIn(0f, scrollMaxPx)
                    // dorongan melewati ujung daftar (daftar tidak bisa digulir: seluruh dorongan;
                    // bisa digulir: sisa setelah batas bawah) dipakai sebagai karet pepat
                    val over = if (scrollMaxPx <= 2f) rawS else rawS - scrollMaxPx
                    overPx = if (Config.overBounce && !soloMedia && over > 0f) {
                        val maxO = (Config.overMaxDp * d).coerceAtLeast(1f)
                        maxO * (1f - exp(-over / maxO))
                    } else 0f
                    if (scrollMaxPx > 2f && progress >= topP - 0.01f) sliderPoke = true
                    applyState()
                    if (Config.verbose) logT("progress", "p=$progress")
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    taken = false
                    val v = velocityTracker?.let {
                        it.computeCurrentVelocity(1000)
                        it.yVelocity
                    } ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    val vUp = -v / d
                    val fUp = vUp > Config.flingOpenDpS
                    val fDown = vUp < -Config.flingOpenDpS
                    val openAt = Config.openAt
                    val target = if (soloMedia) {
                        if (baseProgress < 0.5f) { if (fUp || (!fDown && progress >= openAt)) 1f else 0f }
                        else { if (progress < 0.97f) 0f else 1f }
                    } else if (fourState()) {
                        snapTarget4(baseProgress, progress, fUp, fDown)
                    } else if (baseProgress < 0.5f) {
                        when {
                            fDown -> 0f
                            fUp -> if (progress > 1.6f) 2f else 1f
                            progress < openAt -> 0f
                            else -> if (progress > 1.5f) 2f else 1f
                        }
                    } else {
                        when {
                            fUp -> 2f
                            fDown -> if (baseProgress > 1.5f) 1f else 0f
                            progress < openAt + 0.15f -> 0f
                            else -> round(progress).coerceIn(1f, 2f)
                        }
                    }
                    if (target != progress || (soloMedia && target <= 0.01f)) snap(target)
                    // lepas jari saat karet di ujung daftar masih ditarik: pantul kembali dengan goyang cair
                    // (sama untuk daftar yang bisa digulir maupun tidak)
                    if (Config.overBounce && !soloMedia && progress >= maxProg() - 0.03f) {
                        val kick = if (fUp) (vUp / 6000f).coerceIn(0f, 1f) * Config.overMaxDp * d * 0.5f else 0f
                        val from = max(overPx, kick)
                        if (from > 1f) springBackOver(from) else overPx = 0f
                    } else overPx = 0f
                    if (progress >= maxProg() - 0.03f && scrollMaxPx > 2f && abs(v) > 250f && Config.flingFactor > 0f) {
                        flingScroll(-v * Config.flingFactor)
                    }
                }
            }
            p.result = true
            return
        }

        // ketukan pil: halaman media = buka media player; halaman jumlah = buka Notification Center
        if (pillTouch && (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)) {
            val tap = a == MotionEvent.ACTION_UP && !pillMoved && SystemClock.uptimeMillis() - pillDownAt < 450L
            val onMedia = pillMediaT >= 0.5f
            pillTouch = false
            velocityTracker?.recycle()
            velocityTracker = null
            if (tap && pillInRect) {
                if (onMedia && mediaAvailable) {
                    cancelNativeTouch(p)
                    openSoloMedia()
                    p.result = true
                    return
                } else if (!onMedia && lastCount > 0) {
                    cancelNativeTouch(p)
                    log("pil: ketuk halaman jumlah, buka Notification Center")
                    snap(1f)
                    p.result = true
                    return
                }
            }
        }
    }

    private fun cancelNativeTouch(p: XC_MethodHook.MethodHookParam) {
        try {
            val c = MotionEvent.obtain(p.args[0] as MotionEvent)
            c.action = MotionEvent.ACTION_CANCEL
            XposedBridge.invokeOriginalMethod(p.method, p.thisObject, arrayOf<Any?>(c))
            c.recycle()
        } catch (t: Throwable) { log("cancel gagal: $t") }
    }

    // deteksi apakah titik sentuh berada di atas seek bar / progress bar media player.
    // Hanya jalur topmost view (findViewAt) + parent chain, agar view seek bar yang
    // berada di BELAKANG overlay (mis. pil) tidak salah terdeteksi.
    private fun findSeekBarView(root: View, rawX: Float, rawY: Float): View? {
        val target = findViewAt(root, rawX, rawY) ?: return null
        var v: View? = target
        while (v != null) {
            val cls = v.javaClass.name
            val idName = try {
                if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else ""
            } catch (_: Throwable) { "" }
            val clsL = cls.lowercase()
            val idL = idName.lowercase()
            val mediaAncestor = hasMediaAncestor(v)
            val ok = if (v is android.widget.AbsSeekBar) {
                v.isEnabled
            } else {
                if (!mediaAncestor) return null  // jangan bypass di luar konteks media
                clsL.contains("seek") || clsL.contains("scrub") || clsL.contains("slider") || clsL.contains("timeline") || clsL.contains("progress") || clsL.contains("bar") ||
                    idL.contains("seek") || idL.contains("scrub") || idL.contains("slider") || idL.contains("timeline") || idL.contains("progress") || idL.contains("bar") ||
                    idL.contains("duration") || idL.contains("elapsed") || idL.contains("position")
            }
            if (ok) {
                logT("seekHit", "${v.javaClass.simpleName}#${idName}", discrete = true)
                return v
            }
            v = v.parent as? View
        }
        logT("seekMiss", "target=${target.javaClass.simpleName}#${try { if (target.id != View.NO_ID) target.resources.getResourceEntryName(target.id) else "" } catch (_: Throwable) { "" }}", discrete = true)
        return null
    }

    private fun hasMediaAncestor(v: View): Boolean {
        var p: ViewParent? = v.parent
        while (p is View) {
            val cls = p.javaClass.name.lowercase()
            val id = try { if (p.id != View.NO_ID) p.resources.getResourceEntryName(p.id).lowercase() else "" } catch (_: Throwable) { "" }
            if (cls.contains("media") || cls.contains("player") || id.contains("media") || id.contains("player") ||
                id.contains("qs_media") || id.contains("media_controls")) return true
            p = (p as View).parent
        }
        return false
    }

    private fun findViewAt(root: View, rawX: Float, rawY: Float): View? {
        if (!root.isShown) return null
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        if (rawX < loc[0] || rawY < loc[1] || rawX >= loc[0] + root.width || rawY >= loc[1] + root.height) return null
        if (root is ViewGroup) {
            for (i in root.childCount - 1 downTo 0) {
                val child = root.getChildAt(i)
                val found = findViewAt(child, rawX, rawY)
                if (found != null) return found
            }
        }
        return root
    }

    // ---- pengaman gestur / animasi menggantung ----

    private fun armWatchdog() {
        mainHandler.removeCallbacks(touchWatch)
        mainHandler.postDelayed(touchWatch, 2500L)
    }

    private fun watchdog() {
        try {
            val idle = SystemClock.uptimeMillis() - lastTouchAt
            if (idle < 2400L) {
                mainHandler.postDelayed(touchWatch, 2500L - idle)
                return
            }
            if (taken || pillTaken || pillRubber != RUBBER_NONE || sliderDrag) {
                val pillWas = pillTaken || pillRubber != RUBBER_NONE
                taken = false
                pillTaken = false
                pillRubber = RUBBER_NONE
                pillTouch = false
                sliderDrag = false
                soloBlock = false
                velocityTracker?.recycle()
                velocityTracker = null
                if (pillWas) springBackPill(pillPullX, pillPullY)
                log("watchdog: gestur menggantung dilepas")
            }
            settleIfMid()
            if (soloMedia && progress <= 0.02f && animator?.isRunning != true && soloAnim?.isRunning != true) {
                clearSolo()
                applyState()
            }
        } catch (t: Throwable) {
            once("watchdogFail") { log("watchdog gagal: $t") }
        }
    }

    private fun clearSolo() {
        soloMedia = false
        soloCardRef = null
        soloOpenT = 0f
        soloMissAt = 0L
        soloBlock = false
    }

    // tidak ada animasi dan tidak ada jari, tetapi progress masih di tengah: tempel ke keadaan terdekat
    private fun settleIfMid() {
        try {
            if (taken || pillTaken || sliderDrag || screenOff || aod || !applied) return
            if (animator?.isRunning == true || soloAnim?.isRunning == true) return
            val p = progress
            val nr = if (fourState()) snapRound4(p) else round(p).coerceIn(0f, maxProg())
            if (p >= 0f && p <= maxProg() + 0.001f && abs(p - nr) > 0.02f) {
                val t = if (soloMedia) {
                    if (p >= 0.5f) 1f else 0f
                } else if (lastSnapTarget in 0f..maxProg()) {
                    lastSnapTarget
                } else {
                    nr
                }
                log("settle: progress menggantung p=$p -> $t")
                snap(t)
            }
            if (pillMediaAnim?.isRunning != true && !pillTaken && pillMediaT > 0.02f && pillMediaT < 0.98f) {
                snapPillMedia(if (pillMediaT >= 0.5f) 1f else 0f)
            }
        } catch (t: Throwable) {
            once("settleFail") { log("settle gagal: $t") }
        }
    }

    // ---- kurva animasi ----

    private fun settleEase(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x >= 1f) return 1f
        val k = 7.5f
        val v = 1f - exp(-k * x) * (1f + k * x)
        val tail = ((x - 0.88f) / 0.12f).coerceIn(0f, 1f)
        return v + (1f - v) * tail * tail
    }

    private fun springEase(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x >= 1f) return 1f
        val z = Config.springDamp
        if (z >= 0.995f) return settleEase(x)
        val k = 4.6f / z
        val wd = k * sqrt(1f - z * z)
        val env = exp(-z * k * x)
        val v = 1f - env * (cos(wd * x) + (z * k / wd) * sin(wd * x))
        val tail = ((x - 0.88f) / 0.12f).coerceIn(0f, 1f)
        return v + (1f - v) * tail * tail
    }

    private fun feedJelly(p: Float) {
        val now = SystemClock.uptimeMillis()
        val dt = now - jellyLastT
        if (jellyLastT == 0L || dt > 80L) {
            jellyV = 0f
        } else if (dt >= 4L) {
            val v = (p - jellyLastP) / dt * 1000f
            jellyV += (v - jellyV) * 0.5f
        } else {
            return
        }
        jellyLastP = p
        jellyLastT = now
    }

    private fun stopJelly() {
        jellyV = 0f
        jellyLastT = 0L
    }

    private fun finishPillAnim() {
        val an = pillMediaAnim
        if (an != null && an.isRunning) {
            an.cancel()
            pillMediaT = pillMediaTarget
        }
    }

    private fun snap(target: Float) {
        animator?.cancel()
        finishPillAnim()
        if (target <= 0.01f && soloMedia) {
            if (soloAnim?.isRunning == true) {
                soloAnim?.cancel()
                progress = min(progress, max(soloOpenT, 0f))
            }
            soloOpenT = 1f
        }
        val topP = maxProg()
        if (target < topP - 0.01f) scrollAnimator?.cancel()
        if (target >= topP - 0.01f && scrollMaxPx > 2f) sliderPoke = true
        lastSnapTarget = target
        val start = progress
        val closing = target <= 0.01f
        pillWobPending = closing && start > 0.05f
        val an = ValueAnimator.ofFloat(0f, 1f)
        an.duration = ((560f + 240f * abs(target - start)).coerceAtMost(900f) * Config.animScale).toLong()
        an.interpolator = LinearInterpolator()
        an.addUpdateListener {
            val f = it.animatedValue as Float
            val e = if (closing) settleEase(f) else springEase(f)
            progress = (start + (target - start) * e).coerceIn(0f, maxProg() + 0.08f)
            feedJelly(progress)
            applyState()
        }
        var cancelled = false
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (cancelled) return
                stopJelly()
                progress = target
                if (target <= 0.01f) {
                    if (soloMedia) log("solo media OFF")
                    clearSolo()
                    finishPillAnim()
                }
                applyState()
            }
        })
        animator = an
        an.start()
    }

    // pantulan cair setelah karet daftar dilepas
    private fun springBackOver(from: Float) {
        overAnim?.cancel()
        val total = 1.1f
        val w = (2.0 * Math.PI * Config.overHz).toFloat()
        val an = ValueAnimator.ofFloat(0f, 1f)
        an.duration = (total * 1000f).toLong()
        an.interpolator = LinearInterpolator()
        an.addUpdateListener {
            val t = it.animatedFraction * total
            overPx = from * exp(-Config.overDamp * t) * cos(w * t)
            applyState()
        }
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                overPx = 0f
                applyState()
            }
        })
        overAnim = an
        an.start()
    }

    private fun flingScroll(delta: Float) {
        scrollAnimator?.cancel()
        val start = scrollY
        val end = (start + delta).coerceIn(0f, scrollMaxPx)
        if (abs(end - start) < 1f) return
        val an = ValueAnimator.ofFloat(start, end)
        an.duration = (260f + 420f * (abs(end - start) / max(scrollMaxPx, 1f))).toLong().coerceAtMost(800L)
        an.interpolator = DecelerateInterpolator(2.8f)
        an.addUpdateListener {
            scrollY = it.animatedValue as Float
            sliderPoke = true
            applyState()
        }
        scrollAnimator = an
        an.start()
    }

    private fun snapPillMedia(target: Float) {
        pillMediaAnim?.cancel()
        pillMediaTarget = target
        val start = pillMediaT
        val an = ValueAnimator.ofFloat(0f, 1f)
        an.duration = (540f * Config.animScale).toLong()
        an.interpolator = LinearInterpolator()
        an.addUpdateListener {
            val e = springEase(it.animatedValue as Float)
            pillMediaT = (start + (target - start) * e).coerceIn(-0.12f, 1.12f)
            applyState()
        }
        var cancelled = false
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (cancelled) return
                pillMediaT = target
                applyState()
            }
        })
        pillMediaAnim = an
        an.start()
    }

    // ---- karet pil ----

    // tahanan makin besar makin pelan (1:1 di awal, mendatar ke maxV)
    private fun rubberSigned(x: Float, maxV: Float): Float {
        if (maxV <= 0f) return 0f
        val r = maxV * (1f - exp(-abs(x) / maxV))
        return if (x < 0f) -r else r
    }

    // pil memantul kembali dari (fromX, fromY) dengan pegas teredam dan goyang cair
    private fun springBackPill(fromX: Float, fromY: Float) {
        pillPullAnim?.cancel()
        pillPullAnim = null
        if (fromX == 0f && fromY == 0f) {
            pillPullX = 0f
            pillPullY = 0f
            applyState()
            return
        }
        val total = 0.95f
        val w = (2.0 * Math.PI * Config.pillBounceHz).toFloat()
        val an = ValueAnimator.ofFloat(0f, 1f)
        an.duration = (total * 1000f * Config.animScale).toLong()
        an.interpolator = LinearInterpolator()
        an.addUpdateListener {
            val t = it.animatedFraction * total
            val c = exp(-Config.pillBounceDamp * t) * cos(w * t)
            pillPullX = fromX * c
            pillPullY = fromY * c
            applyState()
        }
        var cancelled = false
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (cancelled) return
                pillPullX = 0f
                pillPullY = 0f
                applyState()
            }
        })
        pillPullAnim = an
        an.start()
    }

    private fun clearPillPull() {
        pillPullAnim?.cancel()
        pillPullAnim = null
        pillPullX = 0f
        pillPullY = 0f
        pillRubber = RUBBER_NONE
    }

    // ---- penerapan efek ----

    private fun applyState() {
        try {
            val sv = stackRef?.get()
            val ctx = sv?.context
            if (ctx != null) Guard.init(ctx)
            val locked = ctx != null && isLocked(ctx)
            val onKeyguard = locked && onKeyguardState()
            if (!Config.gesture || !onKeyguard) {
                clearMask(sv)
                if (albumWallpaperMode) {
                    albumWallpaperMode = false
                    albumWallpaperAnim?.cancel()
                    hideAlbumWallpaper()
                    restoreAlbumCover()
                    restoreAlbumTransparent()
                }
                if (applied) { reset(sv, ctx); applied = false }
                if (!locked) { progress = 0f; scrollY = 0f }
                return
            }
            applied = true
            Guard.engaged()
            if (soloMedia && !taken && progress <= 0.02f && animator?.isRunning != true && soloAnim?.isRunning != true) {
                log("solo media: sisa mode media dibersihkan")
                clearSolo()
            }
            if (ctx != null) {
                ensureReceiver(ctx)
                ensureGear(ctx)
            }
            val p = progress
            if (sv != null) {
                if (soloMedia) {
                    val qs = (max(soloOpenT - 1f, p - 1f) * 0.5f).coerceIn(0f, 0.06f)
                    applyStack(sv, min(soloOpenT, aOf(p)), qs)
                } else applyStack(sv, aOf(p), qOf(p), bOf(p))
                val mr = mediaRowRef?.get()
                val coverIv = mr?.let { bestArtView(it) }
                if (coverIv != null && albumClickIv?.get() !== coverIv) {
                    albumClickIv = WeakReference(coverIv)
                    coverIv.setOnClickListener {
                        if (Config.albumWallpaperBg && onKeyguard) toggleAlbumWallpaper(!albumWallpaperMode)
                    }
                }
                if (albumWallpaperMode) {
                    if (!Config.albumWallpaperBg) toggleAlbumWallpaper(false)
                    else {
                        // SystemUI kadang membuat ulang tampilan kunci: pasang lagi lewat post
                        val nowMs = SystemClock.uptimeMillis()
                        val bgGone = albumBgView?.let { it.parent == null || !it.isAttachedToWindow } ?: true
                        if (albumPrepDone && bgGone && nowMs - albumReattachAt > 1500L) {
                            albumReattachAt = nowMs
                            albumPrepDone = false
                            postAlbum { if (albumWallpaperMode) enterAlbumWallpaper() }
                        }
                        val bmp = mediaArtBmp
                        val key = bmp?.let { System.identityHashCode(it).toString() + "|" + it.generationId } ?: ""
                        if (key != albumBgColorKey) {
                            albumBgColorKey = key
                            try {
                                if (bmp != null && !bmp.isRecycled) albumCoverView?.setImageBitmap(bmp)
                            } catch (_: Throwable) { }
                            try { applyAlbumColors(bmp) } catch (_: Throwable) { }
                        }
                    }
                } else {
                    restoreAlbumCover()
                }
            }
        } catch (t: Throwable) { once("applyFail") { log("applyState gagal: $t") } }
    }

    private fun baseOfY(v: View): Float {
        val st = rowState[v]
        return if (st != null && abs(v.translationY - st[1]) < 0.01f) st[0] else v.translationY
    }

    private fun baseOfZ(v: View): Float {
        val st = rowState[v]
        return if (st != null && abs(v.translationZ - st[3]) < 0.01f) st[2] else v.translationZ
    }

    private fun freeClip(sv: View) {
        var v: View? = sv
        var depth = 0
        while (v is ViewGroup && depth < 4) {
            if (!clipOrig.containsKey(v)) clipOrig[v] = booleanArrayOf(v.clipChildren, v.clipToPadding)
            v.clipChildren = false
            v.clipToPadding = false
            v = v.parent as? View
            depth++
        }
    }

    private fun restoreClip() {
        for ((k, o) in clipOrig.entries.toList()) {
            k.clipChildren = o[0]
            k.clipToPadding = o[1]
        }
        clipOrig.clear()
    }

    // ---- morph bentuk kartu saat dibuka / ditutup ----

    private class Morph : ViewOutlineProvider() {
        var l = -1
        var t = -1
        var r = -1
        var b = -1
        var rad = -1f
        var active = false
        var orig: ViewOutlineProvider? = null
        var origClip = false

        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(l, t, r, b, rad)
        }
    }

    private val morphs = WeakHashMap<View, Morph>()
    private val radiusCache = WeakHashMap<View, Float>()

    private fun cardRadius(card: View): Float {
        radiusCache[card]?.let { return it }
        val d = card.resources.displayMetrics.density
        var r = 0f
        try {
            r = (XposedHelpers.callMethod(card, "getCurrentBackgroundRadiusTop") as? Number)?.toFloat() ?: 0f
        } catch (_: Throwable) { }
        if (r < 4f * d || r > 60f * d) r = Config.cardRadiusDp * d
        radiusCache[card] = r
        return r
    }

    private fun applyMorph(card: View, pillW: Float, pillH: Float, sBase: Float, u: Float, ea: Float, real: Float) {
        val w = card.width.toFloat()
        if (w < 2f || real < 2f || u < 0.05f) return
        val e = ea.coerceIn(0f, 1f)
        val tw = e * e * (3f - 2f * e)
        val th = 1f - (1f - e) * (1f - e) * (1f - e)
        val swc = pillW + (w * sBase - pillW) * tw
        val cw = min(w, swc / u)
        val phL = min(pillH / u, real)
        val ch = phL + (real - phL) * th
        val left = (w - cw) / 2f
        val top = (real - ch) / 2f
        val r0 = cardRadius(card)
        val rad = min(min(cw, ch) / 2f, phL / 2f + (r0 - phL / 2f) * th).coerceAtLeast(0f)

        val m = morphs.getOrPut(card) { Morph() }
        if (card.outlineProvider !== m) {
            m.orig = card.outlineProvider
            m.origClip = card.clipToOutline
            card.outlineProvider = m
            m.active = true
        }
        if (!card.clipToOutline) card.clipToOutline = true
        val il = left.toInt()
        val it2 = top.toInt()
        val ir = (left + cw).toInt()
        val ib = (top + ch).toInt()
        if (il != m.l || it2 != m.t || ir != m.r || ib != m.b || abs(rad - m.rad) > 0.4f) {
            m.l = il
            m.t = it2
            m.r = ir
            m.b = ib
            m.rad = rad
            card.invalidateOutline()
        }
    }

    private fun clearMorph(card: View) {
        val m = morphs[card] ?: return
        if (!m.active) return
        m.active = false
        if (card.outlineProvider === m) {
            card.outlineProvider = m.orig
            card.clipToOutline = m.origClip
            card.invalidateOutline()
        }
    }

    private fun ensureDrawHook(sv: View) {
        val vto = sv.viewTreeObserver
        if (!vto.isAlive) return
        if (drawHookView?.get() === sv && drawVto?.get() === vto) return
        drawVto?.get()?.let { if (it.isAlive) it.removeOnPreDrawListener(drawListener) }
        vto.addOnPreDrawListener(drawListener)
        drawHookView = WeakReference(sv)
        drawVto = WeakReference(vto)
    }

    // fade-in kartu 1 dan 2, terhubung dengan fade-out pil
    private fun linkedFade(a: Float, shift: Float = 0f): Float {
        val from = Config.cardFadeFrom
        val to = max(Config.cardFadeTo, from + 0.05f)
        return ((a - from - shift) / (to - from)).coerceIn(0f, 1f)
    }

    private fun openFadeOf(i: Int, n: Int, a: Float, opens: FloatArray): Float {
        if (!Config.openFade || a >= 0.999f || n <= 0) return 1f
        if (soloMedia) return if (Config.mediaOpenFade) linkedFade(a) else 1f
        if (i < 2) return linkedFade(a)
        val maxShift = (0.9f - max(Config.cardFadeTo, Config.cardFadeFrom + 0.05f)).coerceAtLeast(0f)
        val shift = (Config.backFadeDelay + Config.backFadeStep * (i - 2)).coerceIn(0f, maxShift)
        return linkedFade(a, shift)
    }

    private fun sysAlpha(c: View): Float {
        val st = fadeState[c]
        return if (st != null && abs(c.alpha - st[1]) < 0.01f) st[0] else c.alpha
    }

    private fun applyCardFade(card: View, f: Float) {
        val existing = fadeState[card]
        if (f >= 0.999f) {
            if (existing != null) restoreFade(card, existing)
            return
        }
        val st: FloatArray
        if (existing == null) {
            st = floatArrayOf(if (card.alpha < 0.05f) 1f else card.alpha, card.alpha, 0f)
            fadeState[card] = st
        } else {
            st = existing
            if (abs(card.alpha - st[1]) > 0.01f) {
                st[0] = if (card.alpha < 0.05f) 1f else card.alpha
            }
        }
        if (f < 0.02f) {
            st[2] = 1f
            card.alpha = st[0]
            st[1] = card.alpha
            if (card.visibility != View.INVISIBLE) card.visibility = View.INVISIBLE
        } else {
            if (st[2] == 1f) {
                st[2] = 0f
                card.visibility = View.VISIBLE
            }
            val v = st[0] * f
            card.alpha = v
            st[1] = v
        }
    }

    private fun restoreFade(card: View, st: FloatArray) {
        if (st[2] == 1f && card.visibility == View.INVISIBLE) card.visibility = View.VISIBLE
        if (abs(card.alpha - st[1]) < 0.01f) card.alpha = st[0]
        fadeState.remove(card)
    }

    // ---- penataan utama ----
    //
    // a: 0..1 animasi buka tumpukan (keluar dari pil). qIn: 0..1 jam mengecil dan daftar naik (boleh sampai 1.06).
    // Keadaan 2 (q=0): kartu penuh sebanyak full2, sisanya ditumpuk rapat (dock). Keadaan 3 (q=1): daftar penuh
    // dengan jarak kecil, atas dipotong fade, kartu bawah menumpuk (dock) sampai daftar digulir.
    // Karet di ujung daftar (overPx) memakai efek pepat yang sama, baik untuk daftar yang bisa digulir maupun tidak.
    // Media player (splitMedia): kartunya TIDAK ikut tumpukan; di mode media saja (soloMedia) hanya kartu itu.
    private fun applyStack(sv: View, a: Float, qIn: Float, bStage: Float = 1f) {
        val q = qIn.coerceIn(0f, 1f)
        val dm = sv.resources.displayMetrics
        val d = dm.density
        sv.visibility = if (a < 0.02f) View.INVISIBLE else View.VISIBLE
        stackOpen = a > 0.02f
        sv.translationY = 0f
        val g = sv as? ViewGroup ?: return
        freeClip(sv)
        ensureDrawHook(sv)
        liftLimit(sv)
        val loc = IntArray(2)
        sv.getLocationOnScreen(loc)

        val nowMs = SystemClock.uptimeMillis()
        if (nowMs - lastChildDump > 500) {
            lastChildDump = nowMs
            logT("children", dumpChildren(g), discrete = true)
        }

        val mediaRow = refreshMedia(g)
        val split = Config.splitMedia
        var cards = if (soloMedia) {
            if (mediaRow != null) arrayListOf(Pair(mediaRow, baseOfY(mediaRow))) else ArrayList()
        } else collectCards(g, if (split) mediaRow else null)
        if (soloMedia) {
            if (mediaRow != null) {
                soloMissAt = 0L
                for (i in 0 until g.childCount) {
                    val c = g.getChildAt(i)
                    if (c !== mediaRow && alive(c)) c.visibility = View.INVISIBLE
                }
                if (mediaRow.visibility != View.VISIBLE) mediaRow.visibility = View.VISIBLE
            } else {
                val nowS = SystemClock.uptimeMillis()
                if (soloMissAt == 0L) {
                    soloMissAt = nowS
                    mainHandler.postDelayed({ applyState() }, 520L)
                }
                if (nowS - soloMissAt > 450L) {
                    clearSolo()
                    soloAnim?.cancel()
                    animator?.cancel()
                    progress = 0f
                }
            }
        } else if (split && mediaRow != null) {
            if (mediaRow.visibility != View.INVISIBLE) mediaRow.visibility = View.INVISIBLE
            hiddenMediaRef = WeakReference(mediaRow)
        }

        // perubahan jumlah kartu 1-2 frame ditahan, supaya tidak kedip ke tata letak bawaan sistem
        val nowN = SystemClock.uptimeMillis()
        if (Config.stable && !soloMedia && a > 0.02f && lastCardN >= 0 && cards.size != lastCardN) {
            if (cards.size != pendCardN) {
                pendCardN = cards.size
                pendCardNAt = nowN
                logT("memberHold", "n=${cards.size} was=$lastCardN", discrete = true)
            }
            if (nowN - pendCardNAt < 34L) {
                val held = heldCards(g)
                if (held.isNotEmpty()) cards = held
            } else {
                pendCardN = -1
                lastCardN = cards.size
                logT("member", "n=${cards.size} solo=$soloMedia open=$stackOpen a=${"%.2f".format(a)} kids=${g.childCount}", discrete = true)
                logT("memberWhy", dumpChildren(g), discrete = true)
                keepCards(cards)
            }
        } else if (Config.stable) {
            if (cards.size != lastCardN) {
                lastCardN = cards.size
                logT("member", "n=${cards.size} solo=$soloMedia open=$stackOpen a=${"%.2f".format(a)} kids=${g.childCount}", discrete = true)
            }
            pendCardN = -1
            if (!soloMedia) keepCards(cards)
        }
        val n = cards.size

        val restTop = dm.heightPixels * Config.restFrac
        val bottom2 = dm.heightPixels * Config.bottom2Frac
        val smallTop = dm.heightPixels * Config.smallFrac
        val bump = (qIn - q).coerceAtLeast(0f) * (restTop - smallTop)
        val targetTop = restTop + (smallTop - restTop) * q - bump
        val count = notifCount(g, if (split) mediaRow else null)

        if (n == 0) {
            sv.alpha = (a * 8f).coerceAtMost(1f)
            scrollMaxPx = 0f
            scrollY = 0f
            updateLabels(sv, a, targetTop, count)
            hideSlider()
            updateMask(sv, false, 0f, smallTop, d)
            updateDim(sv, 0f)
            return
        }

        if (Config.cardBgDump) once("cardBg") { logCardBg(cards[0].first) }

        val limit = dm.heightPixels * Config.listBottomFrac
        // v0.69: garis merah (Config.countFrac) jadi acuan tepi bawah kartu paling bawah. Stack 1 & 2
        // tidak boleh melewatinya pada keadaan mana pun, jadi batas tata letaknya ikut diturunkan.
        val dockStyle = Config.dockStack2 && !soloMedia
        // garis merah tumpukan keadaan 2 berdiri sendiri (Config.deckFrac): menggeser posisi pil
        // (countFrac) tidak ikut menggeser kartu di belakang kartu 1
        val limitUse = if (dockStyle) min(limit, dm.heightPixels * Config.deckFrac) else limit
        val bottom2Use = if (dockStyle) min(bottom2, limitUse) else bottom2
        val minPeek = Config.minPeekDp * d
        val slide = (1f - a) * Config.slideDp * d

        val baseYs = FloatArray(n) { cards[it].second }
        val hs = FloatArray(n) { visH(cards[it].first) }
        val step = Config.scaleStep.coerceIn(0f, 0.12f)

        val top2 = if (soloMedia) bottom2 - hs[0] + Config.soloDownDp * d else restTop

        // v0.69: tata letak dan animasi kartu diambil dari file gaya yang aktif
        val anim = stackAnimation()
        val metrics = StackMetrics(
            hs, top2, Config.gap2Dp * d, smallTop, Config.gap3Dp * d,
            bottom2Use, limitUse, minPeek, step, Config.overlap2Dp * d,
            Config.front2Scale.coerceIn(1f, 1.2f), d
        )
        val list2 = if (n <= Config.noStack2) {
            plainList(hs, top2, Config.gap2Dp * d).takeIf { it.bottom[n - 1] <= bottom2Use }
        } else null
        val la = list2 ?: anim.state2(metrics)
        val lb = anim.state3(metrics)

        scrollMaxPx = max(0f, lb.bottom[n - 1] - limitUse)
        if (q < 0.999f) scrollY = 0f
        scrollY = scrollY.coerceIn(0f, scrollMaxPx)
        val scroll = scrollY

        // dihitung sebelum titik asal, karena menghitung ulang pillGeo
        updateLabels(sv, a, targetTop, count)

        val pg = pillGeo
        val toPill = Config.pillOn && pg[2] > 1f && pg[3] > 1f
        val origin: Float
        if (toPill) {
            // tepi bawah pil: kartu dikecilkan setinggi pil, jadi titik tengahnya jatuh tepat
            // di titik tengah pil (lihat perhitungan 'center' di bawah)
            origin = pg[1] + pg[3]
        } else {
            var o = dm.heightPixels * Config.originFrac
            for (i in 0 until n) o = max(o, la.bottom[i])
            origin = o
        }
        val pillCX = pg[0] + pg[2] / 2f
        val pillCY = pg[1] + pg[3] / 2f
        val openScale = Config.openScale.coerceIn(0.2f, 1f)

        // v0.59: posisi akhir keadaan 3 (gulir + tumpukan bawah) dihitung SEBELUM digabung dengan keadaan 2,
        // jadi saat swipe kartu bergerak langsung ke tujuannya, tidak turun dulu ke bawah layar.
        // Daftar tidak digeser karet ke atas saat di ujung bawah (efek pepat di bawah yang dipakai)
        val dock = if (scrollMaxPx > 0f) min(Config.dockDp * d, scrollMaxPx - scroll) else 0f
        val fullLimit = limitUse - dock
        val ref = (Config.dockRefDp * d).coerceAtLeast(1f)
        val dScale = Config.dockScale.coerceIn(0f, 0.3f)
        for (i in 0 until n) {
            var b = lb.bottom[i] - scroll - bump
            if (scrollMaxPx > 0f) {
                val o = b - fullLimit
                if (o > 0f) {
                    b = if (dock < 1f) fullLimit else fullLimit + dock * (1f - exp(-o / (dock * 1.3f)))
                    lb.scale[i] *= 1f - dScale * min(1f, o / ref)
                }
            }
            lb.bottom[i] = b
        }

        val bottoms = FloatArray(n)
        val scales = FloatArray(n)
        val opens = FloatArray(n)
        val finals = FloatArray(n)
        anim.compose(
            StackCompose(
                la, lb, a, q, Config.stagger, Config.openStagger, origin,
                Config.firstSpeed.coerceIn(1f, 5f), hs, Config.gap2Dp * d, limitUse,
                bottoms, scales, opens, finals
            )
        )

        sv.alpha = if (soloMedia || a >= 0.999f) 1f else (a * 8f).coerceAtMost(1f)

        // efek jelly selama animasi lepas-jari
        val animRunning = animator?.isRunning == true || soloAnim?.isRunning == true
        val jl = if (animRunning) min(abs(jellyV) * 0.02f, 0.05f) * Config.jelly else 0f
        // pepat cair: tumpukan diskala ke arah batas atas (smallTop) sehingga tepi atasnya tetap.
        // Positif = memendek, negatif = melar saat memantul kembali. Berlaku untuk daftar scrollable maupun tidak.
        val maxO = (Config.overMaxDp * d).coerceAtLeast(1f)
        val squishV = if (q >= 0.999f && !soloMedia && overPx != 0f) {
            ((overPx / maxO) * Config.overSquish).coerceIn(-0.12f, 0.3f)
        } else 0f
        val sqTop = squishV

        val verbose = Config.verbose
        val sb = StringBuilder()
        if (verbose) sb.append("n=$n q=${"%.2f".format(q)} scroll=${scroll.toInt()}/${scrollMaxPx.toInt()}")

        var rightEdge = 0f
        var c0Top = 0f
        var c0Bottom = 0f
        val ios26 = anim.backStyle == StackBackStyle.FLAT
        // garis merah: batas bawah kartu yang tidak boleh dilewati pada keadaan mana pun
        val dockLine = if (dockStyle) limitUse else Float.MAX_VALUE
        for (i in 0 until n) {
            val card = cards[i].first
            val baseY = cards[i].second
            val baseZ = baseOfZ(card)
            val h = hs[i]
            val real = h.coerceAtLeast(1f)
            rightEdge = max(rightEdge, (loc[0] + card.right).toFloat())

            val kind = if (q < 0.5f) la.kind[i] else lb.kind[i]
            val s = scales[i]

            val naturalCenter = loc[1] + baseY + real / 2f

            val ea = opens[i]
            val morphing = Config.morph && toPill && ea < 0.999f
            val bsx: Float
            val bsy: Float
            val center: Float
            var cs = 1f
            if (morphing) {
                if (Config.openGrow) {
                    val cwFull = card.width * s
                    if (cwFull > 2f) {
                        val e0 = ea.coerceIn(0f, 1f)
                        val tw = e0 * e0 * (3f - 2f * e0)
                        val fit = (pg[2] + (cwFull - pg[2]) * tw) / cwFull
                        cs = fit.coerceIn(Config.openContentMin.coerceIn(0.2f, 1f), 1f)
                    }
                }
                bsx = s * cs
                bsy = s * cs
                val depth = min(i, 3) * Config.openDepthDp * d * (1f - ea)
                center = pillCY + ((finals[i] - h * s / 2f) - pillCY) * ea + depth
            } else {
                val sx0 = if (toPill) (pg[2] / card.width.toFloat()).coerceIn(0.05f, 1f) else openScale
                val sy0 = if (toPill) (pg[3] / real).coerceIn(0.05f, 1f) else openScale
                bsx = sx0 + (s - sx0) * ea
                bsy = sy0 + (s - sy0) * ea
                // v1.3: pusat grow-in bertumpu pada titik tengah pil. Kartu ditarik ke (pillCX, pillCY),
                // bukan ke tepi bawah pil, jadi kartu yang tinggi terlihatnya terpotong (Stack 1 & 2)
                // tetap mengecil ke pusat yang sama dan dock seolah tumbuh dari tengah pil.
                center = if (toPill) pillCY + ((finals[i] - h * s / 2f) - pillCY) * ea
                    else bottoms[i] - h * bsy / 2f
            }
            val sx = bsx * (1f - jl * 0.7f) * (1f + squishV * Config.overWide)
            val sy = bsy * (1f + jl) * (1f - squishV)
            if (verbose) {
                sb.append(" [").append(card.javaClass.simpleName.take(14)).append(" k=").append(kind)
                    .append(" h=").append(card.height).append("/").append(h.toInt()).append("]")
            }

            val centerQ = if (sqTop != 0f) smallTop + (center - smallTop) * (1f - sqTop) else center
            // jangan sampai tepi bawah kartu turun melewati garis merah
            var cy = centerQ + slide
            if (dockLine != Float.MAX_VALUE) {
                val halfH = real * sy / 2f
                if (cy + halfH > dockLine) {
                    val lim = dockLine - halfH
                    // v1.3: garis merah tidak boleh memaksa kartu muncul dari titik default saat pil
                    // digeser ke bawah garis itu. Kunci hanya sekuat progres buka (ea), jadi kartu tetap
                    // tumbuh dari pil di posisi mana pun dan baru patuh garis merah ketika sudah terbuka.
                    cy += (lim - cy) * ea
                }
            }
            // jangan biarkan tepi atas kartu melewati batas atas (smallTop / bawah jam): saat animasi
            // (terutama bounce karet + spring) kartu 1 bisa terdorong ke atas dan terpotong oleh clip.
            // Kunci posisi agar top >= smallTop, sehingga tidak ada bagian kartu yang terpotong.
            // hanya saat animasi lepas-jari (bounce karet + spring); pada scroll normal
            // kartu harus tetap bisa naik melewati batas atas (state 3).
            if (animRunning) {
                val topHalf = real * sy / 2f
                val topLimit = smallTop + topHalf
                if (cy < topLimit) cy = topLimit
            }
            if (i == 0) {
                c0Top = cy - real * sy / 2f
                c0Bottom = cy + real * sy / 2f
            }
            val wy = baseY + (cy - naturalCenter)
            val wz = baseZ + (n - i) * 3f * d

            val cardCX = loc[0] + card.left + card.width / 2f
            val wx = if (toPill) ((1f - ea) * (pillCX - cardCX)).coerceIn(-dm.widthPixels * 0.45f, dm.widthPixels * 0.45f) else 0f
            val st = rowState[card]
            val prevWx = if (st != null && st.size > 4) st[4] else 0f
            var appliedWx = prevWx
            if (wx != 0f || prevWx != 0f) {
                if (abs(card.translationX - prevWx) < 0.5f) {
                    card.translationX = wx
                    appliedWx = wx
                }
            }

            card.pivotX = card.width / 2f
            card.pivotY = real / 2f
            card.translationY = wy
            card.translationZ = wz
            card.scaleX = sx
            card.scaleY = sy
            if (morphing) applyMorph(card, pg[2], pg[3], s, s * cs, ea, real) else clearMorph(card)
            var vis = openFadeOf(i, n, a, opens)
            if (ios26 && i >= 1) {
                // Stack 1: kartu belakang terlihat selebar strip yang mengintip di bawah kartu depan
                // (keadaan 2 punya strip, kartu lain menyusul saat memisah). Tumpukan bawah daftar
                // (q mendekati 1) selalu terlihat.
                val sep = bottoms[i] - bottoms[i - 1]
                val keep = ((q - 0.85f) / 0.15f).coerceIn(0f, 1f)
                // saat buka/tutup (a < 1) kartu belakang keluar dari pil: tidak disaring jarak,
                // supaya ikut terlihat tumbuh dari pil bersama kartu 1
                val sepFade = if (a < 0.999f) 1f else (sep / (STACK_SEP_FADE_DP * d)).coerceIn(0f, 1f)
                vis *= max(sepFade, keep)
            }
            applyCardFade(card, vis)

            run {
                val csy = cy
                val iy0 = (real / 2f + (smallTop - csy) / sy.coerceAtLeast(0.01f)).toInt()
                val bottomClip = if (Config.stable && rawH(card) > h + 2f) h.toInt().coerceIn(1, card.height) else card.height
                val topClip = if (q > 0f && iy0 > 0) min(iy0, bottomClip - 1).coerceAtLeast(0) else 0
                card.clipBounds = if (topClip > 0 || bottomClip < card.height) {
                    Rect(0, topClip, card.width, bottomClip)
                } else null
            }
            rowState[card] = floatArrayOf(baseY, wy, baseZ, wz, appliedWx)
        }

        if (anim.backStyle != StackBackStyle.STACK) anchorLabel(sv, c0Top, c0Bottom, smallTop, n, d)
        val gapCenter = if (rightEdge > 0f && rightEdge < dm.widthPixels - 8f * d) {
            (rightEdge + dm.widthPixels) / 2f
        } else dm.widthPixels - 6f * d

        updateMask(sv, q >= 0.999f && scroll > 0.5f, scroll, smallTop, d)
        updateDim(sv, q)
        updateSlider(sv, q, smallTop, limit, gapCenter)
        if (verbose) logT("cards", sb.toString())
    }

    // ---- label ----

    private fun makeLabel(ctx: Context, sp: Float, bold: Boolean, gravity: Int): TextView {
        val t = TextView(ctx)
        t.setTextColor(Color.WHITE)
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        t.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        t.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        t.gravity = gravity
        t.alpha = 0f
        t.visibility = View.INVISIBLE
        t.isClickable = false
        t.isFocusable = false
        return t
    }

    private fun countText(count: Int): String =
        if (count == 1) "\u2022 1 Notification" else "\u2022 $count Notifications"

    private fun ensureLabels(root: ViewGroup) {
        if (labelCenter?.parent === root && labelCount?.parent === root && pill?.parent === root) return
        if (!root.isAttachedToWindow) return
        (labelCenter?.parent as? ViewGroup)?.removeView(labelCenter)
        (labelCount?.parent as? ViewGroup)?.removeView(labelCount)
        (pill?.parent as? ViewGroup)?.removeView(pill)
        val ctx = root.context

        // pil dipasang lebih dulu dari teks, jadi teks selalu tergambar di atas pil
        val pv = PillView(ctx)
        pillCreatedAt = SystemClock.uptimeMillis()
        pv.visibility = View.INVISIBLE
        root.addView(pv, ViewGroup.LayoutParams(2, 2))
        pill = pv
        pillBlur = null
        pillBlurTries = 0
        pillLastBlur = -1
        pillLastTint = -1
        pillLastRad = -1f
        pillXosBlur = null
        pillXosTries = 0

        val lc = makeLabel(ctx, Config.labelSp, true, Gravity.START)
        lc.text = "Notification Center"
        val ln = makeLabel(ctx, 14f, false, Gravity.CENTER_HORIZONTAL)
        root.addView(lc, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(ln, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        labelCenter = lc
        labelCount = ln
    }

    private fun pillFade(a: Float): Float {
        val from = Config.pillFadeFrom
        val to = max(Config.pillFadeTo, from + 0.05f)
        return (1f - (a - from) / (to - from)).coerceIn(0f, 1f)
    }

    private fun pillGrowT(a: Float): Float =
        if (a > 0.001f) settleEase((a / Config.pillGrowEnd.coerceIn(0.1f, 1f)).coerceIn(0f, 1f)) else 0f

    // kapan judul "Notification Center" muncul pada tahap 2 -> 3 (ditentukan file gaya)
    private fun labelStageFade(): Float = stackAnimation().labelFade(qOf(progress))

    private fun updateLabels(sv: View, a: Float, targetTop: Float, count: Int) {
        val root = sv.rootView as? ViewGroup ?: return
        ensureLabels(root)
        val lc = labelCenter ?: return
        val ln = labelCount ?: return

        val sg = sv as? ViewGroup
        if (!labelsBlocked(root) && sg != null) refreshMedia(sg)
        lastCount = count
        if (!mediaAvailable && pillMediaT > 0.01f) {
            pillMediaAnim?.cancel()
            pillMediaT = 0f
        }
        if (Config.splitMedia && mediaAvailable && count == 0 && pillMediaT < 0.99f &&
            pillMediaAnim?.isRunning != true) {
            pillMediaT = 1f
        }

        ln.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * Config.pillScale)
        pillGeo = pillRect(root, count)

        if (labelsBlocked(root)) {
            hideLabels(fadePill = true)
            return
        }

        val dm = root.resources.displayMetrics
        val d = dm.density
        val rl = IntArray(2)
        root.getLocationOnScreen(rl)
        val mt = pillMediaT.coerceIn(0f, 1f)

        // "Notification Center": tidak tampil di mode media saja / bila dimatikan
        val a1 = if (!Config.labels || soloMedia) 0f else ((a - 0.3f) / 0.5f).coerceIn(0f, 1f) * labelStageFade()
        lc.visibility = if (a1 > 0.01f) View.VISIBLE else View.INVISIBLE
        lc.alpha = a1
        lc.setTextSize(TypedValue.COMPLEX_UNIT_SP, Config.labelSp)
        lc.setPadding((Config.labelLeftDp * d).toInt(), 0, 0, 0)
        val hc = if (lc.height > 0) lc.height.toFloat() else 26f * d
        lc.translationY = targetTop - rl[1] - hc - 6f * d

        // teks jumlah = isi pil
        val a2 = if (count > 0) {
            when {
                Config.countAlways -> 1f
                Config.pillOn -> pillFade(a)
                else -> (1f - a * 3f).coerceIn(0f, 1f)
            }
        } else 0f
        ln.visibility = if (a2 > 0.01f && mt < 0.985f) View.VISIBLE else View.INVISIBLE
        if (count > 0) {
            val t = countText(count)
            if (ln.text.toString() != t) ln.text = t
        }

        // pil dihitung dulu supaya popS / popA yang dipakai teks di frame ini sudah terbaru
        updatePill(root, a, count, rl)

        val pvN = pill
        val gt = if (Config.pillOn) pillGrowT(a) else 0f
        val hn = if (ln.height > 0) ln.height.toFloat() else 24f * d

        // teks jumlah ikut pop-bounce bersama pil (popS / popA yang sama), ikut karet dan goyang cair pil
        val pop = pvN?.popS ?: 1f
        val popAlpha = pvN?.popA ?: 1f
        ln.alpha = a2 * (1f - mt) * popAlpha
        ln.translationX = -7f * d * mt + pillPullX
        ln.translationY = dm.heightPixels * Config.countFrac - rl[1] - hn / 2f - Config.pillRiseDp * d * gt + pillPullY
        val ks = 1f + Config.pillGrowScale * gt
        ln.scaleX = ks * pop * (pvN?.lblScX ?: 1f)
        ln.scaleY = ks * pop * (pvN?.lblScY ?: 1f)

        ln.translationZ = pvN?.translationZ ?: 0f
    }

    private fun hideLabels(fadePill: Boolean = false) {
        labelCenter?.let { it.alpha = 0f; it.visibility = View.INVISIBLE }
        labelCount?.let { it.alpha = 0f; it.visibility = View.INVISIBLE }
        hidePill(fadePill)
        hideSlider()
    }

    // v0.68: judul "Notification Center" mengikuti kartu 1
    // iOS 26: menempel di atas kartu 1 (ikut naik saat tumpukan terbuka, tetap di garis atas saat digulir)
    // iOS 18: di bawah kartu 1, kartu 2 dst di bawah judul, ikut tergulir bersama daftar
    private fun anchorLabel(sv: View, top0: Float, bottom0: Float, smallTop: Float, n: Int, d: Float) {
        val lc = labelCenter ?: return
        val root = sv.rootView as? ViewGroup ?: return
        if (lc.parent !== root) return
        val rl = IntArray(2)
        root.getLocationOnScreen(rl)
        val hc = if (lc.height > 0) lc.height.toFloat() else 26f * d
        if (stackAnimation().labelPlacement == StackLabelPlacement.BELOW) {
            val y = bottom0 + stackAnimation().labelPadDp * d
            lc.translationY = y - rl[1]
            // hilang saat tergulir melewati garis atas daftar; tanpa kartu 2 tidak ada judul
            val fadeTop = ((y + hc - smallTop) / hc).coerceIn(0f, 1f)
            lc.alpha = lc.alpha * fadeTop * (if (n >= 2) 1f else 0f)
        } else {
            lc.translationY = max(top0, smallTop) - rl[1] - hc - 6f * d
        }
    }

    // ---- pil kaca di belakang "N Notifications" ----

    // Geometri pil diam dalam piksel layar: [left, top, lebar, tinggi]
    private fun pillRect(root: ViewGroup, count: Int): FloatArray {
        val dm = root.resources.displayMetrics
        val d = dm.density
        val ln = labelCount
        val scale = Config.pillScale
        val tw = ln?.paint?.measureText(countText(max(count, 1))) ?: (140f * d)
        val th = if (ln != null && ln.height > 0) ln.height.toFloat() else 24f * d
        val countW = (tw + 2f * Config.pillPadHDp * d) * scale
        val maxW = (dm.widthPixels - 28f * d).coerceAtLeast(countW)
        val mediaW = (Config.pillMediaDp * d * scale).coerceIn(countW, maxW)
        val w = countW + (mediaW - countW) * pillMediaT.coerceIn(-0.12f, 1.12f)
        val h = (th + 2f * Config.pillPadVDp * d) * scale
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels * Config.countFrac
        return floatArrayOf(cx - w / 2f, cy - h / 2f, w, h)
    }

    // ---- kartu media player untuk halaman mini di pil ----

    private fun findChild(root: View, depth: Int, pred: (View) -> Boolean): View? {
        if (depth < 0) return null
        if (pred(root)) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val f = findChild(root.getChildAt(i), depth - 1, pred)
                if (f != null) return f
            }
        }
        return null
    }

    private fun isMediaCard(row: View): Boolean {
        val sbn = sbnOf(row)
        if (sbn == null) {
            return row.javaClass.name.contains("MediaContainer") ||
                findChild(row, 6) {
                    it.javaClass.name.contains("MediaContainer") ||
                        it.javaClass.name.contains("MediaCarousel")
                } != null
        }
        val n = sbn.notification
        val pkg = sbn.packageName.orEmpty()
        if (pkg == "com.android.systemui" || recordHints.any { pkg.contains(it, true) }) return false
        if (n.category == Notification.CATEGORY_SYSTEM || n.category == Notification.CATEGORY_PROGRESS) return false
        val hasSession = n.extras?.containsKey("android.mediaSession") == true
        val transport = n.category == Notification.CATEGORY_TRANSPORT
        return hasSession || transport
    }

    private fun sbnOf(row: View): StatusBarNotification? = try {
        val entry = XposedHelpers.getObjectField(row, "mEntry")
        XposedHelpers.getObjectField(entry, "mSbn") as? StatusBarNotification
    } catch (_: Throwable) {
        null
    }

    private fun metaOf(row: View): Array<String> {
        val out = arrayOf("", "", "")
        val n = sbnOf(row)
        if (n != null) {
            val ex = n.notification.extras
            out[0] = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            out[1] = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            out[2] = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
            if (out[0].isNotBlank()) return out
        }
        val title = findChild(row, 9) {
            it is TextView && it.visibility == View.VISIBLE && !it.text.isNullOrBlank()
        } as? TextView
        if (title != null) {
            out[0] = title.text.toString()
            val sub = findChild(row, 9) {
                it is TextView && it.visibility == View.VISIBLE && it !== title && !it.text.isNullOrBlank()
            } as? TextView
            if (sub != null) out[1] = sub.text.toString()
        }
        return out
    }

    private fun bestArtView(row: View): ImageView? {
        val d = row.resources.displayMetrics.density
        val cardArea = max(1, row.width).toFloat() * max(1, row.height).toFloat()
        var best: ImageView? = null
        var bestScore = -1e9f
        fun walk(v: View, depth: Int) {
            if (depth > 9) return
            if (v is ImageView && v.visibility == View.VISIBLE && (v.drawable != null || v.background != null) && v.width > 0 && v.height > 0) {
                val w = v.width.toFloat()
                val h = v.height.toFloat()
                val area = w * h
                val id = idName(v).lowercase()
                var sc = 0f
                sc += if (w / h in 0.75f..1.35f) 40f else -60f
                if (area < (34f * d) * (34f * d)) sc -= 80f
                if (area > cardArea * 0.55f) sc -= 80f
                sc += min(area / (d * d), 30000f) / 600f
                if (id.contains("album") || id.contains("cover") || id.contains("artwork") || id.contains("art")) sc += 60f
                // gambar yang hanya punya background lebih lemah dari gambar di drawable
                if (v.drawable == null) sc -= 25f
                if (id.contains("bg") || id.contains("background") || id.contains("blur") || id.contains("backdrop") ||
                    id.contains("scrim") || id.contains("gradient") || id.contains("icon") || id.contains("badge")
                ) sc -= 70f
                if (sc > bestScore) {
                    bestScore = sc
                    best = v
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(row, 0)
        return best
    }

    private fun refreshArt(row: View, now: Long) {
        val sbn = sbnOf(row)
        val li = try { sbn?.notification?.getLargeIcon() } catch (_: Throwable) { null }
        val iv = bestArtView(row)
        val panel = panelRef?.get()
        val keyBase = System.identityHashCode(iv?.drawable).toString() + "|" + System.identityHashCode(iv?.background).toString()
        val key = keyBase + "|" + mediaTitle + "|" + System.identityHashCode(li)
        val cachedOk = mediaArtBmp?.let { artDetailScore(it) > 0f } == true
        if (key == mediaArtKey && cachedOk) return
        if (now - mediaArtFailAt < 1500L) return
        // try sources in order: album view drawable, album view background, panel prev artwork, media data artwork icon
        val candidates = ArrayList<Drawable?>()
        iv?.drawable?.let { candidates.add(it) }
        iv?.background?.let { candidates.add(it) }
        // panel previous artwork (mPrevArtwork)
        if (panel != null) {
            for (fname in listOf("mPrevArtwork", "prevArtwork")) {
                try {
                    val f = panel.javaClass.getDeclaredField(fname)
                    f.isAccessible = true
                    (f.get(panel) as? Drawable)?.let { candidates.add(it) }
                } catch (_: Throwable) { }
            }
            // media data artwork (mMediaData.artwork)
            try {
                val mdField = panel.javaClass.getDeclaredField("mMediaData")
                mdField.isAccessible = true
                val md = mdField.get(panel)
                if (md != null) {
                    for (fname in listOf("artwork", "mArtwork", "albumArt")) {
                        try {
                            val f = md.javaClass.getDeclaredField(fname)
                            f.isAccessible = true
                            val v = f.get(md)
                            if (v is Drawable) candidates.add(v)
                            else if (v is Bitmap) candidates.add(BitmapDrawable(row.resources, v))
                        } catch (_: Throwable) { }
                    }
                    // try getter
                    try {
                        val m = md.javaClass.getMethod("getArtwork")
                        val v = m.invoke(md)
                        if (v is Drawable) candidates.add(v)
                        else if (v is Bitmap) candidates.add(BitmapDrawable(row.resources, v))
                    } catch (_: Throwable) { }
                }
            } catch (_: Throwable) { }
        }
        // large icon from notification
        if (li != null) try { li.loadDrawable(row.context) } catch (_: Throwable) { null }?.let { candidates.add(it) }

        var firstAny: Bitmap? = null
        var best: Bitmap? = null
        var bestScore = 0f
        for (dr in candidates) {
            val bmp = extractBitmapFromDrawable(dr) ?: continue
            if (firstAny == null) firstAny = bmp
            val sc = artDetailScore(bmp)
            if (sc > bestScore) { bestScore = sc; best = bmp }
        }
        // placeholder abu-abu polos tidak dipakai selama ada gambar yang punya detail
        val picked = best ?: firstAny
        if (picked != null) {
            mediaArtBmp = picked
            mediaArtKey = key
            mediaArtFailAt = 0L
            return
        }
        // sebagian pemutar menggambar cover di anak view: ambil tampilan view-nya
        if (iv != null) captureArtView(iv)?.let {
            mediaArtBmp = it
            mediaArtKey = key
            mediaArtFailAt = 0L
            return
        }
        mediaArtFailAt = now
    }

    /** Skor detail gambar: 0 atau kurang berarti placeholder polos (mis. kotak abu-abu). */
    private fun artDetailScore(bmp: Bitmap): Float {
        if (bmp.isRecycled) return -1f
        if (bmp.width < 16 || bmp.height < 16) return -1f
        if (bmp.config == Bitmap.Config.HARDWARE) return 1f
        return try {
            val s = Bitmap.createScaledBitmap(bmp, 32, 32, true)
            val colors = HashSet<Int>()
            var sum = 0.0
            var sum2 = 0.0
            var n = 0
            var opaque = 0
            for (y in 0 until s.height) {
                for (x in 0 until s.width) {
                    val c = s.getPixel(x, y)
                    if (Color.alpha(c) < 32) continue
                    opaque++
                    colors.add(((Color.red(c) shr 4) shl 8) or ((Color.green(c) shr 4) shl 4) or (Color.blue(c) shr 4))
                    val lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000.0
                    sum += lum
                    sum2 += lum * lum
                    n++
                }
            }
            if (s !== bmp) s.recycle()
            if (n == 0 || opaque < 32) return -1f
            val mean = sum / n
            val std = kotlin.math.sqrt((sum2 / n - mean * mean).coerceAtLeast(0.0))
            if (colors.size < 6 || std < 8.0) return -1f
            (colors.size * 2.0 + std).toFloat()
        } catch (_: Throwable) { -1f }
    }

    private fun captureArtView(v: ImageView): Bitmap? {
        val w = v.width
        val h = v.height
        if (w <= 0 || h <= 0) return null
        return try {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val dr = v.drawable
            if (dr != null) {
                dr.setBounds(0, 0, w, h)
                dr.draw(c)
            } else {
                v.draw(c)
            }
            if (artDetailScore(out) <= 0f) null else out
        } catch (_: Throwable) { null }
    }

    private fun unwrapDrawable(d: Drawable?, depth: Int = 0): Drawable? {
        if (d == null || depth > 6) return d
        return when (d) {
            is BitmapDrawable -> d
            is android.graphics.drawable.LayerDrawable -> {
                var best: Drawable? = null
                var bestArea = -1
                for (i in 0 until d.numberOfLayers) {
                    val ld = d.getDrawable(i) ?: continue
                    val area = ld.intrinsicWidth * ld.intrinsicHeight
                    if (area > bestArea) { bestArea = area; best = ld }
                }
                unwrapDrawable(best ?: (if (d.numberOfLayers > 0) d.getDrawable(0) else null), depth + 1)
            }
            is android.graphics.drawable.DrawableContainer -> {
                val cur = try { d.current } catch (_: Throwable) { null }
                if (cur != null && cur !== d) (unwrapDrawable(cur, depth + 1) ?: cur)
                else {
                    try {
                        val cs = d.constantState
                        val nd = cs?.newDrawable()
                        if (nd != null && nd !== d) unwrapDrawable(nd, depth + 1) else d
                    } catch (_: Throwable) { d }
                }
            }
            is android.graphics.drawable.InsetDrawable -> unwrapDrawable(try { d.drawable } catch (_: Throwable) { null }, depth + 1) ?: d
            is android.graphics.drawable.ClipDrawable -> unwrapDrawable(try { d.drawable } catch (_: Throwable) { null }, depth + 1) ?: d
            is android.graphics.drawable.ScaleDrawable -> unwrapDrawable(try { d.drawable } catch (_: Throwable) { null }, depth + 1) ?: d
            is android.graphics.drawable.RotateDrawable -> unwrapDrawable(try { d.drawable } catch (_: Throwable) { null }, depth + 1) ?: d
            is android.graphics.drawable.TransitionDrawable -> {
                val cur = try { d.current } catch (_: Throwable) { null }
                if (cur != null && cur !== d) (unwrapDrawable(cur, depth + 1) ?: cur)
                else try { unwrapDrawable(d.getDrawable(0), depth + 1) } catch (_: Throwable) { d }
            }
            else -> {
                // try reflection for wrappers
                for (fname in listOf("mDrawable", "mInner", "drawable")) {
                    try {
                        val f = d.javaClass.getDeclaredField(fname)
                        f.isAccessible = true
                        val inner = f.get(d) as? Drawable
                        if (inner != null && inner !== d) return unwrapDrawable(inner, depth + 1)
                    } catch (_: Throwable) { }
                }
                try {
                    val m = d.javaClass.getMethod("getDrawable")
                    val inner = m.invoke(d) as? Drawable
                    if (inner != null && inner !== d) return unwrapDrawable(inner, depth + 1)
                } catch (_: Throwable) { }
                d
            }
        }
    }

    private fun extractBitmapFromDrawable(d: Drawable?): Bitmap? {
        if (d == null) return null
        val u = unwrapDrawable(d)
        if (u is BitmapDrawable) {
            val b = u.bitmap
            if (b != null && !b.isRecycled) {
                return if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
            }
        }
        // rasterize
        return try {
            val iw = if (d.intrinsicWidth > 0) d.intrinsicWidth else 256
            val ih = if (d.intrinsicHeight > 0) d.intrinsicHeight else 256
            val cap = 1024
            val sc = min(cap.toFloat() / iw.toFloat(), cap.toFloat() / ih.toFloat()).coerceAtLeast(1f)
            val bw = (iw * sc).toInt().coerceAtLeast(1)
            val bh = (ih * sc).toInt().coerceAtLeast(1)
            val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            d.setBounds(0, 0, bw, bh)
            d.draw(c)
            out
        } catch (_: Throwable) { null }
    }

    private fun snapshotArt(d: Drawable?): Bitmap? {
        if (d == null) return null
        return try {
            val size = 128
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val src = (d as? BitmapDrawable)?.bitmap
            if (src != null) {
                if (src.isRecycled) return null
                val soft = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
                if (soft == null) return null
                val sq = min(soft.width, soft.height)
                val l = (soft.width - sq) / 2
                val t = (soft.height - sq) / 2
                c.drawBitmap(soft, Rect(l, t, l + sq, t + sq), Rect(0, 0, size, size), Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                val copy = d.constantState?.newDrawable()?.mutate() ?: return null
                val iw = if (copy.intrinsicWidth > 0) copy.intrinsicWidth else size
                val ih = if (copy.intrinsicHeight > 0) copy.intrinsicHeight else size
                val sc = max(size / iw.toFloat(), size / ih.toFloat())
                c.translate((size - iw * sc) / 2f, (size - ih * sc) / 2f)
                c.scale(sc, sc)
                copy.setBounds(0, 0, iw, ih)
                copy.draw(c)
            }
            out
        } catch (t: Throwable) {
            null
        }
    }

    private fun refreshMedia(g: ViewGroup): View? {
        val now = SystemClock.uptimeMillis()
        if (soloMedia) {
            val s = soloCardRef?.get() as? View
            if (s != null && alive(s) && isMediaCard(s)) {
                mediaRowRef = WeakReference(s)
                mediaAvailable = true
                // mode pil/solo: judul dan cover harus tetap diperbarui
                val meta = metaOf(s)
                if (meta[0].isNotBlank()) mediaTitle = meta[0]
                if (meta[1].isNotBlank()) mediaText = meta[1] else if (meta[2].isNotBlank()) mediaText = meta[2]
                refreshArt(s, now)
                return s
            }
        }
        val cached = mediaRowRef?.get() as? View
        if (cached != null && alive(cached) && isMediaCard(cached) && now - mediaScanAt < 300L) {
            mediaAvailable = true
            return cached
        }
        mediaScanAt = now
        val old = cached
        var row: View? = null
        if (old != null && alive(old) && isMediaCard(old)) {
            row = old
        } else {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (alive(c) && isMediaCard(c)) { row = c; break }
            }
        }
        if (row == null) {
            if (mediaAvailable) log("pil: media player hilang")
            mediaAvailable = false
            mediaRowRef = null
            mediaTitle = ""
            mediaText = ""
            mediaArtBmp = null
            mediaArtKey = ""
            return null
        }
        if (row !== old) {
            log("pil: baris media -> ${sbnOf(row)?.packageName}")
            mediaTitle = ""
            mediaText = ""
            mediaArtBmp = null
            mediaArtKey = ""
        }
        val meta = metaOf(row)
        if (meta[0].isNotBlank()) mediaTitle = meta[0]
        if (meta[1].isNotBlank()) mediaText = meta[1] else if (meta[2].isNotBlank()) mediaText = meta[2]
        refreshArt(row, now)
        mediaRowRef = WeakReference(row)
        mediaAvailable = true
        return row
    }

    // ---- Album Art Wallpaper mode ----

    private fun extractDominantColors(bmp: Bitmap?, count: Int = 5): List<Int> {
        if (bmp == null) return listOf(Color.DKGRAY, Color.GRAY)
        val small = try { Bitmap.createScaledBitmap(bmp, 64, 64, true) } catch (_: Throwable) { return listOf(Color.GRAY) }
        val buckets = HashMap<Int, Int>()
        for (y in 0 until small.height step 2) {
            for (x in 0 until small.width step 2) {
                val c = small.getPixel(x, y)
                val r = (Color.red(c) shr 4) shl 4
                val g = (Color.green(c) shr 4) shl 4
                val b = (Color.blue(c) shr 4) shl 4
                val key = (r shl 16) or (g shl 8) or b
                buckets[key] = (buckets[key] ?: 0) + 1
            }
        }
        val sorted = buckets.entries.sortedByDescending { it.value }
        val result = mutableListOf<Int>()
        for (e in sorted) {
            val c = Color.rgb((e.key shr 16) and 0xFF, (e.key shr 8) and 0xFF, e.key and 0xFF)
            if (result.none { colorDistance(it, c) < 50f }) {
                result.add(c)
                if (result.size >= count) break
            }
        }
        if (result.isEmpty()) result.add(Color.GRAY)
        while (result.size < 3) result.add(result.last())
        return result
    }

    private fun colorDistance(a: Int, b: Int): Float {
        val dr = Color.red(a) - Color.red(b)
        val dg = Color.green(a) - Color.green(b)
        val db = Color.blue(a) - Color.blue(b)
        return kotlin.math.sqrt((dr * dr + dg * dg + db * db).toDouble()).toFloat()
    }

    private fun toggleAlbumWallpaper(on: Boolean) {
        if (on && !Config.albumWallpaperBg) return
        if (on == albumWallpaperMode) return
        albumWallpaperMode = on
        albumReattachAt = SystemClock.uptimeMillis()
        if (on) {
            // jangan ubah isi view SystemUI di tengah layout/draw: kerjakan setelah frame selesai
            albumPrepDone = false
            postAlbum { if (albumWallpaperMode) enterAlbumWallpaper() }
        } else {
            try { exitAlbumWallpaper() } catch (_: Throwable) { }
            restoreAlbumCover()
            restoreAlbumTransparent()
            albumBgColorKey = ""
        }
        applyState()
    }

    // jalankan perubahan view di luar layout/draw SystemUI, supaya SystemUI tidak crash
    private fun postAlbum(block: () -> Unit) {
        try {
            mainHandler.post {
                try { block() } catch (t: Throwable) {
                    log("album: gagal: ${android.util.Log.getStackTraceString(t)}")
                }
            }
        } catch (_: Throwable) { }
    }

    private fun ensureAlbumWallpaper(root: ViewGroup): ViewGroup {
        // host yang sama dengan jam: wallpaper berada di bawah host, jam di atas host
        val clock = findClockView(root)
        var host = (clock?.parent as? ViewGroup) ?: root
        if (!host.isAttachedToWindow || unsafeHost(host)) host = root
        val sameHost = clock != null && clock.parent === host

        val dm = host.resources.displayMetrics
        val side = (min(dm.widthPixels * 0.72f, dm.heightPixels * 0.32f)).toInt().coerceAtLeast(1)

        val bg = albumBgView ?: AlbumWallpaperBgView(host.context).also {
            it.alpha = 0f
            it.isClickable = false
            albumBgView = it
        }
        // background: menutupi wallpaper total, dipasang tepat di bawah jam supaya jam tetap di atasnya
        if (bg.layoutParams !is FrameLayout.LayoutParams) {
            bg.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        // pindahkan background hanya kalau belum ada, atau kalau dia berada di atas jam
        val curIdx = if (bg.parent === host) host.indexOfChild(bg) else -1
        val clockIdx = if (sameHost) host.indexOfChild(clock) else -1
        val needsMove = bg.parent !== host || (clockIdx >= 0 && curIdx > clockIdx)
        if (needsMove) {
            (bg.parent as? ViewGroup)?.removeView(bg)
            val cIdx = if (sameHost) host.indexOfChild(clock) else -1
            val dv = dimView
            val dIdx = if (dv != null && dv.parent === host) host.indexOfChild(dv) else -1
            val target = when {
                dIdx >= 0 && (cIdx < 0 || dIdx < cIdx) -> dIdx
                cIdx >= 0 -> cIdx
                else -> 0
            }
            try {
                host.addView(bg, target.coerceIn(0, host.childCount))
            } catch (_: Throwable) {
                try { host.addView(bg, 0) } catch (_: Throwable) { }
            }
        }
        // wallpaper bawaan ditutup: naikkan background, jam, dan kartu media
        try { if (bg.elevation < 4f) bg.elevation = 4f } catch (_: Throwable) { }
        if (clock != null) {
            try {
                if (albumClockView?.get() !== clock) {
                    albumClockView = WeakReference(clock)
                    albumClockElevation = clock.elevation
                }
                if (clock.elevation < 6f) clock.elevation = 6f
            } catch (_: Throwable) { }
        }

        // cover dibungkus FrameLayout penuh layar supaya bisa di tengah
        var wrap = albumCoverHost?.get()
        val cover = albumCoverView ?: ImageView(host.context).also {
            it.scaleType = ImageView.ScaleType.CENTER_CROP
            it.alpha = 0f
            it.isClickable = true
            it.setOnClickListener { toggleAlbumWallpaper(false) }
            albumCoverView = it
        }
        if (wrap == null || wrap.parent !== host) {
            val old = albumCoverHost?.get()
            if (old != null) (old.parent as? ViewGroup)?.removeView(old)
            wrap = FrameLayout(host.context).apply {
                clipChildren = false
                clipToPadding = false
                setLayerType(View.LAYER_TYPE_NONE, null)
                try { elevation = 10f } catch (_: Throwable) { }
            }
            if (cover.parent !== wrap) {
                (cover.parent as? ViewGroup)?.removeView(cover)
                wrap.addView(cover)
            }
            wrap.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            try { host.addView(wrap) } catch (_: Throwable) { }
            albumCoverHost = WeakReference(wrap)
        }
        if (cover.parent !== wrap) {
            (cover.parent as? ViewGroup)?.removeView(cover)
            try { wrap.addView(cover) } catch (_: Throwable) { }
        }
        val clp = cover.layoutParams as? FrameLayout.LayoutParams
        if (clp == null || clp.width != side || clp.height != side) {
            cover.layoutParams = FrameLayout.LayoutParams(side, side, android.view.Gravity.CENTER)
            try {
                val rad = side * 0.055f
                cover.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, rad)
                    }
                }
                cover.clipToOutline = true
            } catch (_: Throwable) { }
        }
        // wrapper cover selalu paling atas
        if (host.indexOfChild(wrap) != host.childCount - 1) {
            (wrap.parent as? ViewGroup)?.removeView(wrap)
            try { host.addView(wrap) } catch (_: Throwable) { }
        }
        return host
    }

    // naikkan layar media dan jam supaya berada di atas background wallpaper album
    private fun raiseAlbumLayers(host: ViewGroup, views: List<View?>) {
        for (v in views) {
            var cur: View? = v
            while (cur != null && cur !== host) {
                try {
                    if (!albumElevSaved.containsKey(cur)) albumElevSaved[cur] = cur.elevation
                    if (cur.elevation < 8f) cur.elevation = 8f
                } catch (_: Throwable) { }
                cur = cur.parent as? View
            }
        }
    }

    private fun restoreAlbumLayers() {
        for ((v, e) in albumElevSaved.entries.toList()) {
            try { v.elevation = e } catch (_: Throwable) { }
        }
        albumElevSaved.clear()
    }

    // sembunyikan lapisan wallpaper bawaan supaya background album yang terlihat
    private fun hideStockWallpaper(host: ViewGroup) {
        val found = ArrayList<View>()
        fun walk(g: ViewGroup, depth: Int) {
            if (depth > 6) return
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i) ?: continue
                if (c === albumBgView || c === albumCoverHost?.get() || c === albumCoverView) continue
                val n = c.javaClass.name
                if (n.contains("Wallpaper") || n.contains("wallpaper")) found.add(c)
                else if (c is ViewGroup) walk(c, depth + 1)
            }
        }
        try { walk(host, 0) } catch (_: Throwable) { }
        for (v in found) {
            try {
                if (albumHiddenWallpapers.none { it === v }) {
                    albumHiddenWallpapers.add(v)
                    v.visibility = View.INVISIBLE
                }
            } catch (_: Throwable) { }
        }
        if (found.isNotEmpty()) log("album: wallpaper disembunyikan ${found.size}")
    }

    private fun restoreStockWallpaper() {
        for (v in albumHiddenWallpapers) {
            try { if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE } catch (_: Throwable) { }
        }
        albumHiddenWallpapers.clear()
    }

    // sekali per aktivasi: data layer untuk memeriksa urutan jam dan background
    private fun logAlbumLayer(host: ViewGroup) {
        val bg = albumBgView
        val clock = albumClockView?.get() ?: findClockView(host)
        val bi = if (bg != null && bg.parent === host) host.indexOfChild(bg) else -1
        val ci = if (clock != null && clock.parent === host) host.indexOfChild(clock) else -1
        log(
            "album: parent=${host.javaClass.name} anak=${host.childCount} " +
                "bgIdx=$bi jamIdx=$ci elevBg=${bg?.elevation ?: -1f} elevJam=${clock?.elevation ?: -1f}"
        )
        try {
            val sb = StringBuilder("album: isi=")
            for (i in 0 until host.childCount) {
                val c = host.getChildAt(i)
                sb.append(i).append(':').append(c.javaClass.simpleName)
                sb.append('[').append(c.width).append('x').append(c.height).append(']')
                if (c.visibility != View.VISIBLE) sb.append("(tak tampak)")
                if (c.elevation > 0f) sb.append("e").append(c.elevation)
                if (i < host.childCount - 1) sb.append(", ")
            }
            log(sb.toString())
        } catch (_: Throwable) { }
    }

    private fun enterAlbumWallpaper() {
        val sv = stackRef?.get() ?: return
        albumReattachAt = SystemClock.uptimeMillis()
        // pastikan cover yang dipakai adalah gambar terbaru, bukan placeholder abu-abu
        mediaRowRef?.get()?.let { row ->
            if (mediaArtBmp?.let { artDetailScore(it) > 0f } != true) mediaArtKey = ""
            mediaArtFailAt = 0L
            refreshArt(row, SystemClock.uptimeMillis())
        }
        val rootView = sv.rootView as? ViewGroup ?: return
        val clock = findClockView(rootView)
        val root = (clock?.parent as? ViewGroup) ?: rootView
        val albumHost = ensureAlbumWallpaper(root)
        logAlbumLayer(albumHost)
        val bmp = mediaArtBmp
        albumCoverView?.setImageBitmap(bmp)
        val key = bmp?.let { System.identityHashCode(it).toString() + "|" + it.generationId } ?: ""
        if (key != albumBgColorKey) {
            albumBgColorKey = key
            applyAlbumColors(bmp)
        }
        // bagian struktur cukup sekali per aktivasi, dan sudah di luar layout/draw
        val mrNow = mediaRowRef?.get()
        try { hideOriginalCover() } catch (_: Throwable) { }
        try { makeTransparentTree(mrNow) } catch (_: Throwable) { }
        try { makeTransparentAncestors(mrNow, albumHost) } catch (_: Throwable) { }
        val clockNow = findClockView(albumHost)
        try { makeTransparent(clockNow) } catch (_: Throwable) { }
        try { makeTransparentAncestors(clockNow, albumHost) } catch (_: Throwable) { }
        try { raiseAlbumLayers(albumHost, listOf(mrNow)) } catch (_: Throwable) { }
        albumPrepDone = true
        albumBgView?.alpha = 0f
        albumCoverView?.alpha = 0f
        albumCoverView?.scaleX = 0.6f
        albumCoverView?.scaleY = 0.6f
        albumWallpaperAnim?.cancel()
        val an = ValueAnimator.ofFloat(0f, 1f)
        an.duration = (360f * Config.animScale).toLong().coerceIn(300L, 450L)
        an.interpolator = DecelerateInterpolator()
        an.addUpdateListener {
            val t = it.animatedValue as Float
            try {
                albumBgView?.alpha = t
                albumCoverView?.alpha = t
                albumCoverView?.scaleX = 0.6f + 0.4f * t
                albumCoverView?.scaleY = 0.6f + 0.4f * t
            } catch (_: Throwable) { }
        }
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                albumBgView?.alpha = 1f
                albumCoverView?.alpha = 1f
                albumCoverView?.scaleX = 1f
                albumCoverView?.scaleY = 1f
            }
        })
        albumWallpaperAnim = an
        an.start()
    }

    private fun exitAlbumWallpaper() {
        val bg = albumBgView
        val cover = albumCoverView
        if (bg == null && cover == null) return
        albumWallpaperAnim?.cancel()
        val start = cover?.alpha ?: 1f
        val an = ValueAnimator.ofFloat(start, 0f)
        an.duration = (300f * Config.animScale).toLong().coerceIn(250L, 400L)
        an.addUpdateListener {
            val t = it.animatedValue as Float
            try {
                bg?.alpha = t
                cover?.alpha = t
                cover?.scaleX = 0.6f + 0.4f * t
                cover?.scaleY = 0.6f + 0.4f * t
            } catch (_: Throwable) { }
        }
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                hideAlbumWallpaper()
            }
        })
        albumWallpaperAnim = an
        an.start()
    }

    private fun hideAlbumWallpaper() {
        val bg = albumBgView
        val cover = albumCoverView
        val wrap = albumCoverHost?.get()
        albumBgView = null
        albumCoverView = null
        albumCoverHost = null
        albumPrepDone = false
        try {
            albumClockView?.get()?.let { if (albumClockElevation >= 0f) it.elevation = albumClockElevation }
        } catch (_: Throwable) { }
        albumClockView = null
        albumClockElevation = -1f
        try { restoreAlbumLayers() } catch (_: Throwable) { }
        try { restoreStockWallpaper() } catch (_: Throwable) { }
        // melepas view juga di luar layout/draw
        postAlbum {
            try { (wrap?.parent as? ViewGroup)?.removeView(wrap) } catch (_: Throwable) { }
            try { bg?.parent?.let { (it as ViewGroup).removeView(bg) } } catch (_: Throwable) { }
            try { cover?.parent?.let { (it as ViewGroup).removeView(cover) } } catch (_: Throwable) { }
        }
    }

    // warna dominan + warna highlight (warna yang menonjol walau porsinya kecil)
    private fun applyAlbumColors(bmp: Bitmap?) {
        val doms = extractDominantColors(bmp)
        val accents = extractAccentColors(bmp, doms)
        (albumBgView as? AlbumWallpaperBgView)?.setBitmap(bmp)
        (albumBgView as? AlbumWallpaperBgView)?.setColors(doms, accents)
    }

    private fun extractAccentColors(bmp: Bitmap?, dominants: List<Int>, count: Int = 3): List<Int> {
        if (bmp == null || bmp.isRecycled) return emptyList()
        val small = try { Bitmap.createScaledBitmap(bmp, 48, 48, true) } catch (_: Throwable) { return emptyList() }
        if (small.isRecycled) return emptyList()
        val buckets = HashMap<Int, Int>()
        val total = (small.width * small.height).coerceAtLeast(1)
        for (y in 0 until small.height) {
            for (x in 0 until small.width) {
                val c = small.getPixel(x, y)
                val r = (Color.red(c) shr 5) shl 5
                val g = (Color.green(c) shr 5) shl 5
                val b = (Color.blue(c) shr 5) shl 5
                val key = (r shl 16) or (g shl 8) or b
                buckets[key] = (buckets[key] ?: 0) + 1
            }
        }
        val hsv = FloatArray(3)
        val base = dominants.firstOrNull() ?: Color.DKGRAY
        data class Cand(val color: Int, val sat: Float, val score: Float)
        val cands = ArrayList<Cand>()
        for (e in buckets.entries) {
            Color.colorToHSV(e.key, hsv)
            val share = e.value.toFloat() / total
            // warna jenuh dan terang dapat nilai tinggi, warna dasar ditolak
            val score = hsv[1] * 0.72f + hsv[2] * 0.28f - share * 0.30f
            if (hsv[1] < 0.25f || hsv[2] < 0.15f) continue
            if (colorDistance(e.key, base) < 55f) continue
            cands.add(Cand(e.key, hsv[1], score))
        }
        cands.sortByDescending { it.score }
        val out = ArrayList<Int>()
        for (c in cands) {
            if (out.none { colorDistance(it, c.color) < 55f }) {
                out.add(c.color)
                if (out.size >= count) break
            }
        }
        return out
    }

    // cover kecil di media player mengecil dan memudar keluar
    private fun hideOriginalCover() {
        val row = mediaRowRef?.get() ?: return
        val iv = bestArtView(row) ?: return
        if (albumOriginalCover?.get() === iv && iv.alpha <= 0.01f) return
        if (albumOriginalCover?.get() !== iv) {
            albumOriginalCover = WeakReference(iv)
            albumOriginalAlpha = if (iv.alpha <= 0.01f) 1f else iv.alpha
        }
        if (iv.visibility != View.VISIBLE) iv.visibility = View.VISIBLE
        iv.isClickable = true
        albumCoverAnim?.cancel()
        val fromAlpha = iv.alpha
        val fromScale = if (iv.scaleX <= 0.01f) 1f else iv.scaleX
        val an = ValueAnimator.ofFloat(0f, 1f)
        an.duration = (240f * Config.animScale).toLong().coerceIn(170L, 300L)
        an.interpolator = DecelerateInterpolator()
        an.addUpdateListener {
            val t = it.animatedValue as Float
            iv.alpha = fromAlpha * (1f - t)
            val s = fromScale + (0.6f - fromScale) * t
            iv.scaleX = s
            iv.scaleY = s
        }
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                iv.alpha = 0f
            }
        })
        albumCoverAnim = an
        an.start()
    }

    // cover kecil muncul lagi dengan membesar dan memudar masuk
    private fun restoreAlbumCover() {
        val row = mediaRowRef?.get()
        val candidates = mutableListOf<ImageView>()
        albumOriginalCover?.get()?.let { candidates.add(it) }
        row?.let { bestArtView(it) }?.let { if (it !in candidates) candidates.add(it) }
        albumOriginalCover = null
        if (candidates.isEmpty()) return
        albumCoverAnim?.cancel()
        val target = if (albumOriginalAlpha <= 0f) 1f else albumOriginalAlpha
        for (iv in candidates) {
            if (iv.visibility != View.VISIBLE) iv.visibility = View.VISIBLE
            if (iv.alpha >= target - 0.01f && iv.scaleX >= 0.99f) {
                iv.alpha = target
                iv.scaleX = 1f
                iv.scaleY = 1f
                continue
            }
            val fromAlpha = iv.alpha.coerceIn(0f, 1f)
            val fromScale = if (iv.scaleX <= 0.01f) 0.6f else iv.scaleX
            val an = ValueAnimator.ofFloat(0f, 1f)
            an.duration = (300f * Config.animScale).toLong().coerceIn(220L, 380L)
            an.interpolator = OvershootInterpolator(0.9f)
            an.addUpdateListener {
                val t = it.animatedValue as Float
                iv.alpha = (fromAlpha + (target - fromAlpha) * t).coerceIn(0f, 1f)
                val s = fromScale + (1f - fromScale) * t
                iv.scaleX = s
                iv.scaleY = s
            }
            an.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    iv.alpha = target
                    iv.scaleX = 1f
                    iv.scaleY = 1f
                }
            })
            albumCoverAnim = an
            an.start()
        }
    }

    private fun pointInView(v: View, rawX: Float, rawY: Float): Boolean {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return rawX >= loc[0] && rawX <= loc[0] + v.width &&
            rawY >= loc[1] && rawY <= loc[1] + v.height
    }

    private fun makeTransparent(v: View?) {
        if (v == null) return
        if (!albumTransparentViews.containsKey(v)) albumTransparentViews[v] = v.background
        v.background = null
        try { v.setBackgroundColor(android.graphics.Color.TRANSPARENT) } catch (_: Throwable) { }
    }

    private fun makeTransparentTree(v: View?) {
        if (v == null) return
        makeTransparent(v)
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) makeTransparentTree(v.getChildAt(i))
        }
    }

    private fun makeTransparentAncestors(v: View?, root: ViewGroup?) {
        var cur = v?.parent as? View
        while (cur != null && cur !== root) {
            makeTransparent(cur)
            cur = cur.parent as? View
        }
    }

    private fun restoreAlbumTransparent() {
        for ((v, d) in albumTransparentViews.entries.toList()) {
            try { v.background = d } catch (_: Throwable) { }
        }
        albumTransparentViews.clear()
    }

    private fun beginSoloMedia(byTap: Boolean): Boolean {
        val row = mediaRowRef?.get() as? View
        if (row == null || !isMediaCard(row) || !alive(row)) {
            log("pil: kartu media belum siap")
            return false
        }
        animator?.cancel()
        scrollAnimator?.cancel()
        soloAnim?.cancel()
        pillMediaAnim?.cancel()
        soloMedia = true
        soloMissAt = 0L
        log("solo media ON (tap=$byTap)")
        soloCardRef = WeakReference(row)
        pillMediaT = 1f
        soloOpenT = if (byTap) 0f else 1f
        return true
    }

    private fun openSoloMedia() {
        if (!beginSoloMedia(true)) return
        progress = 1f
        lastSnapTarget = 1f
        val an = ValueAnimator.ofFloat(0f, 1f)
        an.duration = (760f * Config.animScale).toLong()
        an.interpolator = LinearInterpolator()
        an.addUpdateListener {
            soloOpenT = springEase(it.animatedValue as Float)
            feedJelly(soloOpenT)
            applyState()
        }
        var cancelled = false
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (cancelled) return
                stopJelly()
                soloOpenT = 1f
                applyState()
            }
        })
        soloAnim = an
        log("pil: buka media player saja")
        applyState()
        an.start()
    }

    // blur pil: DepthUtil.enableEffectRowBlur (blur notifikasi XOS), cadangan drawable blur platform
    private fun ensurePillBlur(pv: PillView) {
        if (!pv.isAttachedToWindow || pillXosBlur?.get() === pv) return
        if (SystemClock.uptimeMillis() - pillCreatedAt < 700L) return

        if (Config.xosBlur && pillXosTries < 6) {
            pillXosTries++
            try {
                val cl = pv.context.classLoader
                val depth = XposedHelpers.findClass("com.transsion.systemui.blur.DepthUtil", cl)
                val tranCls = XposedHelpers.findClass("com.transsion.hubsdk.api.view.TranView", cl)
                val tv = tranView ?: XposedHelpers.newInstance(tranCls).also { tranView = it }
                XposedHelpers.callStaticMethod(depth, "enableEffectRowBlur", pv, tv)
                pillXosBlur = WeakReference(pv)
                pillBlur = null
                pv.background = null
                pv.useFallback = true
                log("pil: blur notifikasi XOS aktif (DepthUtil.enableEffectRowBlur)")
            } catch (t: Throwable) {
                once("pillXosFail") { log("pil: blur notifikasi XOS gagal: $t") }
            }
            if (pillXosBlur?.get() === pv) return
        }

        if (pillBlur != null || pillBlurTries >= 6) return
        pillBlurTries++
        val bd = try {
            val vri = XposedHelpers.callMethod(pv, "getViewRootImpl")
            if (vri == null) null else XposedHelpers.callMethod(vri, "createBackgroundBlurDrawable") as? Drawable
        } catch (t: Throwable) {
            once("pillBlurFail") { log("pil: createBackgroundBlurDrawable gagal: $t") }
            null
        }
        if (bd != null) {
            pillBlur = bd
            pv.background = bd
            pv.useFallback = false
            pillLastBlur = -1
            pillLastTint = -1
            pillLastRad = -1f
            log("pil: blur drawable ${bd.javaClass.name}")
        } else if (pillBlurTries >= 6) {
            log("pil: blur platform tidak tersedia, pakai kaca transparan biasa")
        }
    }

    // Pil bersama teks "N Notifications". Masuk keadaan 2: pil membesar sedikit, naik sedikit, lalu memudar.
    // Karet tarik (pillPullX/Y) menggeser pil dan pil meregang searah tarikan (liquid).
    private fun updatePill(root: ViewGroup, a: Float, count: Int, rl: IntArray) {
        val pv = pill ?: return
        val pr = pillGeo
        val pa = when {
            !Config.pillOn || (count <= 0 && !mediaAvailable) -> 0f
            Config.countAlways -> 1f
            else -> pillFade(a)
        }
        if (pa < 0.02f || pr[2] < 2f) {
            hidePill()
            return
        }
        val d = root.resources.displayMetrics.density

        val gt = pillGrowT(a)
        val k = 1f + Config.pillGrowScale * gt
        val rise = Config.pillRiseDp * d * gt
        val fw = pr[2] * k
        val fh = pr[3] * k
        val w = fw.toInt()
        val h = fh.toInt()
        val lp = pv.layoutParams
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w
            lp.height = h
            pv.requestLayout()
        }
        val curW = if (pv.width > 4) pv.width.toFloat() else fw
        val curH = if (pv.height > 4) pv.height.toFloat() else fh
        pv.translationX = pr[0] + pr[2] / 2f - curW / 2f - rl[0] + pillPullX
        pv.translationY = pr[1] + pr[3] / 2f - curH / 2f - rl[1] - rise + pillPullY
        if (pv.visibility != View.VISIBLE) {
            if (a < 0.02f) pv.showBouncy() else pv.showNow()
        } else if (a > 0.02f) {
            pv.stopGrow()
        }
        if (a > 0.02f) pv.alpha = pa

        // liquid: pil meregang searah tarikan dan menyempit di sisi lain
        val sMax = (PILL_PULL_DP * d).coerceAtLeast(1f)
        val ax = (abs(pillPullX) / sMax).coerceAtMost(1.5f)
        val ay = (abs(pillPullY) / sMax).coerceAtMost(1.5f)
        pv.setStretch(
            1f + PILL_PULL_STRETCH * (ax - 0.5f * ay),
            1f + PILL_PULL_STRETCH * (ay - 0.5f * ax)
        )

        // menutup dan pil sudah cukup terlihat: goyang pegas cair
        if (Config.pillBounce > 0f && pillWobPending && a <= Config.pillBounceAt && animator?.isRunning == true) {
            pillWobPending = false
            pv.wobble(Config.pillBounce, Config.pillBounceHz, Config.pillBounceDamp)
        }
        pv.translationZ = if (a > 0.001f) -1f else 0f

        val baseR = if (Config.pillRadiusDp >= 0f) Config.pillRadiusDp * d else pr[3] / 2f
        val radius = (baseR * k).coerceIn(0f, min(fw, fh) / 2f)
        val blurR = (Config.pillBlurPx * pa).toInt()
        val tintA = (Config.pillTintA * pa).toInt().coerceIn(0, 255)
        pv.setMedia(pillMediaT, mediaTitle, mediaText, mediaArtBmp)
        pv.setContentSize(pr[2], pr[3])
        if (pillMediaT > 0.01f) pv.invalidate()

        ensurePillBlur(pv)
        val bd = pillBlur
        if (bd != null) {
            try {
                if (blurR != pillLastBlur) {
                    XposedHelpers.callMethod(bd, "setBlurRadius", blurR)
                    pillLastBlur = blurR
                }
                if (tintA != pillLastTint) {
                    XposedHelpers.callMethod(bd, "setColor", Color.argb(tintA, 255, 255, 255))
                    pillLastTint = tintA
                }
                if (abs(radius - pillLastRad) > 0.5f) {
                    XposedHelpers.callMethod(bd, "setCornerRadius", radius)
                    pillLastRad = radius
                }
            } catch (t: Throwable) {
                once("pillBlurSet") { log("pil: atur blur gagal, pakai kaca transparan biasa: $t") }
                pillBlur = null
                pillBlurTries = 99
                pv.background = null
                pv.useFallback = true
                pv.invalidate()
            }
        }
        pv.setFallback(radius, if (pv.useFallback) tintA else 0)
    }

    private fun hidePill(fade: Boolean = false) {
        val pv = pill ?: return
        if (fade) {
            pv.hideBouncy()
        } else {
            pv.cancelAnimations()
            if (pv.visibility != View.INVISIBLE) pv.visibility = View.INVISIBLE
        }
    }

    // pil: latar blur, tint kaca, border, dan halaman mini media player
    private class PillView(ctx: Context) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val gloss = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13.5f, ctx.resources.displayMetrics)
            typeface = Typeface.DEFAULT_BOLD
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 255, 255, 255)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, ctx.resources.displayMetrics)
        }
        private val eqPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val box = RectF()
        private val inner = RectF()
        private val artBox = RectF()
        private val artPath = Path()
        private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var mediaT = 0f
        private var mediaTitle = ""
        private var mediaText = ""
        private var mediaArt: Bitmap? = null
        private var marqueeT0 = 0L
        private var contentW = 0f
        private var contentH = 0f
        private var shown = false
        private var hiding = false
        private var growAnim: ValueAnimator? = null
        var useFallback = true
        private var radius = 0f
        private var fillA = 0

        // skala dasar pil: wob = goyang cair saat menutup, st = peregangan karet, pop = muncul (dibagikan ke teks)
        var wobX = 1f
            private set
        var wobY = 1f
            private set
        private var stX = 1f
        private var stY = 1f
        var popS = 1f
            private set
        var popA = 1f
            private set
        private var wobAnim: ValueAnimator? = null

        // skala teks jumlah (goyang dan karet); pop ditambahkan pemanggil lewat popS
        val lblScX: Float get() = wobX * stX
        val lblScY: Float get() = wobY * stY

        init {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = radius.coerceIn(0f, min(view.width, view.height) / 2f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            clipToOutline = true
        }

        private fun applyScale() {
            scaleX = wobX * stX * popS
            scaleY = wobY * stY * popS
        }

        fun setStretch(sx: Float, sy: Float) {
            if (sx == stX && sy == stY) return
            stX = sx
            stY = sy
            applyScale()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            invalidateOutline()
        }

        fun setFallback(r: Float, a: Int) {
            if (r != radius || a != fillA) {
                if (r != radius) {
                    radius = r
                    invalidateOutline()
                }
                fillA = a
                invalidate()
            }
        }

        fun setMedia(t: Float, title: String, text: String, art: Bitmap?) {
            val changed = t != mediaT
            if (title != mediaTitle || text != mediaText) marqueeT0 = SystemClock.uptimeMillis()
            mediaT = t
            mediaTitle = title
            mediaText = text
            mediaArt = art
            if (changed || t > 0.01f) invalidate()
        }

        fun setContentSize(w: Float, h: Float) {
            if (w != contentW || h != contentH) {
                contentW = w
                contentH = h
                invalidate()
            }
        }

        // hentikan grow-in (pengguna mulai menggeser). Pop dikembalikan ke nilai akhir
        fun stopGrow() {
            growAnim?.cancel()
            growAnim = null
            animate().cancel()
            if (popS != 1f || popA != 1f) {
                popS = 1f
                popA = 1f
                alpha = 1f
                applyScale()
            }
        }

        // goyang cair saat pil kembali muncul setelah menutup
        fun wobble(amp: Float, hz: Float, damp: Float) {
            if (amp <= 0.001f || hz <= 0.01f) return
            wobAnim?.cancel()
            val total = 1.1f
            val w = (2.0 * Math.PI * hz).toFloat()
            val lag = 0.045f
            val an = ValueAnimator.ofFloat(0f, 1f)
            an.duration = (total * 1000f).toLong()
            an.interpolator = LinearInterpolator()
            an.addUpdateListener {
                val t = it.animatedFraction * total
                val tx = exp(-damp * t) * sin(w * t)
                val ty = if (t > lag) exp(-damp * (t - lag)) * sin(w * (t - lag)) else 0f
                wobX = 1f - amp * tx
                wobY = 1f + amp * 0.8f * ty
                applyScale()
            }
            an.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (wobAnim === animation) wobAnim = null
                    wobX = 1f
                    wobY = 1f
                    applyScale()
                }
            })
            wobAnim = an
            an.start()
        }

        fun cancelWobble() {
            val an = wobAnim
            wobAnim = null
            an?.cancel()
            wobX = 1f
            wobY = 1f
            applyScale()
        }

        // muncul dengan pop memantul (overshoot). Skala dan alpha lewat popS / popA, dibaca juga oleh teks jumlah
        fun showBouncy() {
            if (shown && visibility == View.VISIBLE) return
            shown = true
            hiding = false
            stopGrow()
            cancelWobble()
            popS = 0.55f
            popA = 0f
            alpha = 0f
            applyScale()
            visibility = View.VISIBLE
            val an = ValueAnimator.ofFloat(0f, 1f)
            an.duration = (520f * Config.animScale).toLong()
            val ov = OvershootInterpolator(2.2f)
            an.addUpdateListener {
                val f = it.animatedFraction
                popS = 0.55f + 0.45f * ov.getInterpolation(f)
                popA = (f * 3f).coerceAtMost(1f)
                alpha = popA
                applyScale()
            }
            growAnim = an
            an.start()
        }

        fun showNow() {
            stopGrow()
            shown = true
            hiding = false
            popS = 1f
            popA = 1f
            alpha = 1f
            applyScale()
            visibility = View.VISIBLE
        }

        // fade keluar (AOD / layar mati)
        fun hideBouncy() {
            if ((!shown && visibility != View.VISIBLE) || hiding) return
            shown = false
            hiding = true
            stopGrow()
            cancelWobble()
            animate().alpha(0f).scaleX(0.72f).scaleY(0.72f)
                .setDuration((240f * Config.animScale).toLong())
                .setInterpolator(DecelerateInterpolator(2f))
                .withEndAction {
                    if (hiding) {
                        visibility = View.INVISIBLE
                        alpha = 1f
                        stX = 1f
                        stY = 1f
                        popS = 1f
                        popA = 1f
                        applyScale()
                        hiding = false
                    }
                }.start()
        }

        fun cancelAnimations() {
            stopGrow()
            cancelWobble()
            shown = false
            hiding = false
            alpha = 1f
            stX = 1f
            stY = 1f
            popS = 1f
            popA = 1f
            applyScale()
        }

        override fun onDraw(canvas: Canvas) {
            val sc = canvas.save()
            try {
                drawAll(canvas)
            } catch (_: Throwable) {
            } finally {
                try { canvas.restoreToCount(sc) } catch (_: Throwable) { }
            }
            if (mediaT > 0.01f && visibility == View.VISIBLE && isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }

        private fun drawAll(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w < 1f || h < 1f) return
            val r = radius.coerceIn(0f, min(w, h) / 2f)
            box.set(0f, 0f, w, h)
            if (useFallback && fillA > 0) {
                paint.color = Color.argb(fillA, 255, 255, 255)
                canvas.drawRoundRect(box, r, r, paint)
            }
            val mt = mediaT.coerceIn(0f, 1f)
            if (mt > 0.01f) {
                val cw = if (contentW > 1f) min(contentW, w) else w
                val ch = if (contentH > 1f) min(contentH, h) else h
                canvas.save()
                canvas.translate((w - cw) / 2f, (h - ch) / 2f)
                drawMedia(canvas, cw, ch, mt)
                canvas.restore()
            }
            drawGlass(canvas, w, h, r)
        }

        private fun drawMedia(canvas: Canvas, w: Float, h: Float, t: Float) {
            val layer = canvas.saveLayerAlpha(0f, 0f, w, h, (255f * t).toInt().coerceIn(0, 255))
            val inset = 4f * d
            val artW = (h - inset * 2f).coerceAtLeast(1f)
            artBox.set(inset, inset, inset + artW, h - inset)
            canvas.save()
            artPath.reset()
            artPath.addRoundRect(artBox, 7f * d, 7f * d, Path.Direction.CW)
            canvas.clipPath(artPath)
            val art = mediaArt
            if (art != null && !art.isRecycled) {
                canvas.drawBitmap(art, null, artBox, artPaint)
            } else {
                paint.color = Color.argb(70, 255, 255, 255)
                canvas.drawRect(artBox, paint)
                paint.color = Color.WHITE
                val cx = artBox.centerX()
                val cy = artBox.centerY()
                canvas.drawCircle(cx + artW * 0.12f, cy - artW * 0.1f, artW * 0.09f, paint)
                canvas.drawRect(cx - artW * 0.14f, cy - artW * 0.1f, cx - artW * 0.07f, cy + artW * 0.18f, paint)
            }
            canvas.restore()

            val textL = artBox.right + 9f * d
            val eqR = w - 13f * d
            val maxW = (eqR - 10f * d - textL).coerceAtLeast(10f * d)
            val title = if (mediaTitle.isBlank()) "Media player" else mediaTitle
            val sub = if (mediaText.isBlank()) "Sedang diputar" else mediaText
            val ty = h / 2f - 5f * d - (titlePaint.ascent() + titlePaint.descent()) / 2f
            drawMarquee(canvas, title, titlePaint, textL, ty, maxW)
            drawMarquee(canvas, sub, subPaint, textL, ty + 15f * d, maxW)

            val now = SystemClock.uptimeMillis()
            val bw = 2.4f * d
            val gapw = 2.2f * d
            val midY = h / 2f
            for (i in 0..2) {
                val phase = (now % 900L) / 900f + i * 0.22f
                val frac = 0.35f + 0.65f * abs(sin(phase * 2.0 * Math.PI).toFloat())
                val bh = (h * 0.26f) * frac
                val x = eqR - (2 - i) * (bw + gapw)
                canvas.drawRoundRect(x, midY - bh / 2f, x + bw, midY + bh / 2f, bw / 2f, bw / 2f, eqPaint)
            }
            canvas.restoreToCount(layer)
        }

        private fun drawMarquee(canvas: Canvas, s: String, p: Paint, x: Float, y: Float, maxW: Float) {
            val tw = p.measureText(s)
            if (tw <= maxW) {
                canvas.drawText(s, x, y, p)
                return
            }
            val travel = tw - maxW
            val speed = (Config.marqueeDpSec * d).coerceAtLeast(8f)
            val scrollMs = (travel / speed * 1000f).toLong().coerceAtLeast(400L)
            val holdStart = Config.marqueeHoldMs.coerceIn(300L, 6000L)
            val holdEnd = 1100L
            val fade = 220L
            val cycle = holdStart + scrollMs + holdEnd + fade
            val el = SystemClock.uptimeMillis() - marqueeT0
            val t = el % cycle
            var off = 0f
            var alpha = 1f
            when {
                t < holdStart -> {
                    if (el >= cycle && t < fade) alpha = t.toFloat() / fade
                }
                t < holdStart + scrollMs -> off = travel * ((t - holdStart).toFloat() / scrollMs)
                t < holdStart + scrollMs + holdEnd -> off = travel
                else -> {
                    off = travel
                    alpha = 1f - (t - holdStart - scrollMs - holdEnd).toFloat() / fade
                }
            }
            val old = p.alpha
            p.alpha = (old * alpha.coerceIn(0f, 1f)).toInt()
            canvas.save()
            canvas.clipRect(x, y + p.ascent() - 2f * d, x + maxW, y + p.descent() + 2f * d)
            canvas.drawText(s, x - off, y, p)
            canvas.restore()
            p.alpha = old
        }

        private fun drawGlass(canvas: Canvas, w: Float, h: Float, r: Float) {
            val sw = Config.pillBorderDp * d
            val ba = Config.pillBorderA.coerceIn(0, 255)
            if (sw <= 0f || ba <= 0) return
            border.strokeWidth = sw
            border.shader = LinearGradient(
                0f, sw / 2f, 0f, h - sw / 2f,
                intArrayOf(
                    Color.argb(ba, 255, 255, 255),
                    Color.argb((ba * 0.34f).toInt(), 255, 255, 255),
                    Color.argb((ba * 0.14f).toInt(), 255, 255, 255)
                ),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
            val ir = (r - sw / 2f).coerceAtLeast(0f)
            inner.set(sw / 2f, sw / 2f, w - sw / 2f, h - sw / 2f)
            canvas.drawRoundRect(inner, ir, ir, border)

            gloss.strokeWidth = 1f * d
            gloss.shader = LinearGradient(
                0f, 0f, 0f, h * 0.6f,
                Color.argb((ba * 0.5f).toInt(), 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
            inner.set(sw * 1.7f, sw * 1.7f, w - sw * 1.7f, h - sw * 1.7f)
            val ir2 = (r - sw * 1.7f).coerceAtLeast(0f)
            canvas.drawRoundRect(inner, ir2, ir2, gloss)
        }
    }

    // ---- slider scroll (tepi kanan, keadaan 3) ----

    private class SliderView(ctx: Context) : View(ctx) {
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private var thumbTop = 0f
        private var thumbH = 0f

        fun setThumb(top: Float, h: Float) {
            if (top != thumbTop || h != thumbH) {
                thumbTop = top
                thumbH = h
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val r = w / 2f
            canvas.drawRoundRect(0f, thumbTop, w, thumbTop + thumbH, r, r, thumbPaint)
        }
    }

    private fun ensureSlider(root: ViewGroup) {
        if (slider?.parent === root) return
        (slider?.parent as? ViewGroup)?.removeView(slider)
        val sv = SliderView(root.context)
        sv.alpha = 0f
        sv.visibility = View.INVISIBLE
        sv.isClickable = false
        sv.isFocusable = false
        val d = root.resources.displayMetrics.density
        root.addView(sv, ViewGroup.LayoutParams(max(2, (Config.sliderDp * d).toInt()), (200f * d).toInt()))
        slider = sv
        sliderOn = false
    }

    private fun hideSlider() {
        scrollAnimator?.cancel()
        val s = slider
        sliderOn = false
        if (s == null) return
        s.removeCallbacks(sliderHideRunnable)
        s.animate().cancel()
        s.alpha = 0f
        s.visibility = View.INVISIBLE
    }

    private fun fadeSlider(on: Boolean) {
        val s = slider ?: return
        if (on == sliderOn) return
        sliderOn = on
        s.animate().cancel()
        if (on) {
            s.visibility = View.VISIBLE
            s.animate().alpha(1f).setDuration(Config.sliderFadeInMs).start()
        } else {
            s.animate().alpha(0f).setDuration(Config.sliderFadeOutMs).withEndAction {
                if (!sliderOn) s.visibility = View.INVISIBLE
            }.start()
        }
    }

    private fun pokeSlider(s: View) {
        s.removeCallbacks(sliderHideRunnable)
        fadeSlider(true)
        s.postDelayed(sliderHideRunnable, Config.sliderHideMs)
    }

    private fun updateSlider(sv: View, q: Float, top: Float, bottom: Float, centerX: Float) {
        val root = sv.rootView as? ViewGroup ?: return
        if (q < 0.999f || scrollMaxPx < 2f || labelsBlocked(root)) {
            hideSlider()
            lastScrollSeen = scrollY
            sliderPoke = false
            return
        }
        ensureSlider(root)
        val s = slider ?: return
        val dm = root.resources.displayMetrics
        val d = dm.density
        val rl = IntArray(2)
        root.getLocationOnScreen(rl)

        val trackTop = top + 8f * d
        val trackH = (bottom - trackTop).coerceAtLeast(40f * d)
        val viewport = bottom - top
        val thumbH = max(36f * d, trackH * viewport / (viewport + scrollMaxPx)).coerceAtMost(trackH)
        val thumbTop = (trackH - thumbH) * (scrollY / scrollMaxPx).coerceIn(0f, 1f)

        val w = max(2, (Config.sliderDp * d).toInt())
        val h = trackH.toInt()
        val lp = s.layoutParams
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w
            lp.height = h
            s.requestLayout()
        }
        s.translationX = centerX - rl[0] - w / 2f
        s.translationY = trackTop - rl[1]
        (s as SliderView).setThumb(thumbTop, thumbH)

        sliderTrackTop = trackTop
        sliderTrackH = trackH
        sliderThumbH = thumbH

        if (sliderPoke || abs(scrollY - lastScrollSeen) > 0.5f) {
            sliderPoke = false
            pokeSlider(s)
        }
        lastScrollSeen = scrollY
    }

    private fun dragSlider(y: Float) {
        val range = (sliderTrackH - sliderThumbH).coerceAtLeast(1f)
        val frac = ((y - sliderTrackTop - sliderThumbH / 2f) / range).coerceIn(0f, 1f)
        scrollY = frac * scrollMaxPx
        sliderPoke = true
        applyState()
    }

    // ---- fade atas daftar (mask) ----

    private fun ensureMaskHook(v: View) {
        if (maskHooked) return
        maskHooked = true
        try {
            var c: Class<*>? = v.javaClass
            var target: Class<*>? = null
            while (c != null && c != ViewGroup::class.java && c != View::class.java) {
                if (c.declaredMethods.any { it.name == "dispatchDraw" }) { target = c; break }
                c = c.superclass
            }
            if (target == null) {
                log("mask: dispatchDraw tidak ada di ${v.javaClass.name}, potongan atas tetap datar")
                return
            }
            XposedBridge.hookAllMethods(target, "dispatchDraw", object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    try {
                        val view = p.thisObject as? View ?: return
                        if (!maskOn || barState != 1 || view !== stackRef?.get()) return
                        val canvas = p.args[0] as? Canvas ?: return
                        val loc = IntArray(2)
                        view.getLocationOnScreen(loc)
                        val dm = view.resources.displayMetrics
                        val l = -loc[0].toFloat()
                        val t = -loc[1].toFloat()
                        val r = l + dm.widthPixels
                        val b = t + dm.heightPixels
                        val save = canvas.saveLayer(l, t, r, b, null)
                        p.setObjectExtra("ioslSave", save)
                        p.setObjectExtra("ioslRect", floatArrayOf(l, t, r, maskLine - loc[1], maskFade, maskStrength))
                    } catch (t: Throwable) { }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    try {
                        val save = p.getObjectExtra("ioslSave") as? Int ?: return
                        val rc = p.getObjectExtra("ioslRect") as? FloatArray ?: return
                        val canvas = p.args[0] as? Canvas ?: return
                        val l = rc[0]; val t = rc[1]; val r = rc[2]; val line = rc[3]
                        val fade = rc[4]; val st = rc[5]
                        canvas.drawRect(l, t, r, line, maskSolid)
                        if (fade > 1f && st > 0.01f) {
                            val a = (255f * st).toInt().coerceIn(0, 255)
                            maskGrad.shader = LinearGradient(
                                0f, line, 0f, line + fade,
                                Color.argb(a, 0, 0, 0), Color.argb(0, 0, 0, 0), Shader.TileMode.CLAMP
                            )
                            canvas.drawRect(l, line, r, line + fade, maskGrad)
                        }
                        canvas.restoreToCount(save)
                    } catch (t: Throwable) { }
                }
            })
            maskReady = true
            log("mask hook on ${target.name}.dispatchDraw")
        } catch (t: Throwable) {
            log("mask hook gagal: $t")
        }
    }

    private fun clearMask(sv: View?) {
        if (!maskOn && maskStrength == 0f && maskFade == 0f) return
        maskOn = false
        maskStrength = 0f
        maskFade = 0f
        sv?.invalidate()
    }

    private fun updateMask(sv: View, on: Boolean, scroll: Float, line: Float, d: Float) {
        ensureMaskHook(sv)
        val fade = Config.topFadeDp * d
        val st = if (on && fade > 1f) (scroll / (fade * 0.8f)).coerceIn(0f, 1f) else 0f
        val active = on && maskReady
        val changed = active != maskOn || abs(st - maskStrength) > 0.01f
        maskOn = active
        maskLine = line
        maskFade = fade
        maskStrength = st
        if (changed) sv.invalidate()
    }

    // ---- dim wallpaper (keadaan 3) ----

    private fun findClockView(root: ViewGroup): View? {
        val found = ArrayList<View>()
        findViews(root, 0, found) { v ->
            v.javaClass.name.contains("Clock") && v.isShown && v.height > 0
        }
        val c = found.firstOrNull()
        if (c != null) once("clockFound") {
            log("jam: ${c.javaClass.name} di ${(c.parent as? View)?.javaClass?.name}")
        }
        return c
    }

    private fun unsafeHost(g: ViewGroup): Boolean {
        val n = g.javaClass.name
        return g is android.widget.AdapterView<*> || g is android.widget.ScrollView ||
            n.contains("RecyclerView") || n.contains("ViewPager") || n.contains("MotionLayout")
    }

    private fun ensureDim(root: ViewGroup): View {
        val clock = findClockView(root)
        var host = (clock?.parent as? ViewGroup) ?: root
        if (!host.isAttachedToWindow || unsafeHost(host)) host = root
        val sameHost = clock != null && clock.parent === host

        val cur = dimView ?: View(root.context).also {
            it.setBackgroundColor(Color.BLACK)
            it.alpha = 0f
            it.visibility = View.INVISIBLE
            it.isClickable = false
            it.isFocusable = false
            dimView = it
        }

        val placed = cur.parent === host && (
            if (sameHost) host.indexOfChild(cur) == host.indexOfChild(clock) - 1
            else host.indexOfChild(cur) == 0
        )
        if (!placed) {
            (cur.parent as? ViewGroup)?.removeView(cur)
            val idx = if (sameHost) host.indexOfChild(clock).coerceAtLeast(0) else 0
            host.addView(cur, idx, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        return cur
    }

    private fun updateDim(sv: View, q: Float) {
        val root = sv.rootView as? ViewGroup ?: return
        val qd = ((q - 0.1f) / 0.9f).coerceIn(0f, 1f)
        val amt = if (dimBroken || labelsBlocked(root) || !Config.dimOn) 0f
        else (qd * Config.dimAlpha).coerceIn(0f, 0.85f)
        if (amt < 0.005f) {
            hideDim()
            return
        }
        val v = try {
            ensureDim(root)
        } catch (t: Throwable) {
            dimBroken = true
            once("dimFail") { log("dim dimatikan, gagal dipasang: $t") }
            hideDim()
            return
        }
        if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        v.alpha = amt
    }

    private fun hideDim() {
        val v = dimView ?: return
        v.alpha = 0f
        if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE
        try { (v.parent as? ViewGroup)?.removeView(v) } catch (_: Throwable) { }
    }

    private fun reset(sv: View?, ctx: Context?) {
        restoreGear(ctx)
        scrollY = 0f
        scrollAnimator?.cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        pillMediaAnim?.cancel()
        soloAnim?.cancel()
        soloAnim = null
        pillMediaT = 0f
        soloMedia = false
        soloCardRef = null
        soloOpenT = 0f
        soloMissAt = 0L
        stopJelly()
        overAnim?.cancel()
        overPx = 0f
        pillWobPending = false
        clearPillPull()
        stackOpen = false
        hideDim()
        hideLabels()
        albumWallpaperMode = false
        albumWallpaperAnim?.cancel()
        hideAlbumWallpaper()
        restoreAlbumCover()
        restoreClip()
        hiddenMediaRef?.get()?.let { if (it.visibility == View.INVISIBLE) it.visibility = View.VISIBLE }
        hiddenMediaRef = null
        for (c in morphs.keys.toList()) clearMorph(c)
        for (c in fadeState.keys.toList()) {
            val st = fadeState[c] ?: continue
            restoreFade(c, st)
        }
        for (c in rowState.keys.toList()) {
            val st = rowState[c] ?: continue
            if (abs(c.translationY - st[1]) < 0.01f) c.translationY = st[0]
            if (abs(c.translationZ - st[3]) < 0.01f) c.translationZ = st[2]
            if (st.size > 4 && st[4] != 0f) c.translationX = 0f
            c.scaleX = 1f
            c.scaleY = 1f
            c.clipBounds = null
            rowState.remove(c)
        }
        heldRefs.clear()
        if (sv == null) return
        sv.alpha = 1f
        sv.visibility = View.VISIBLE
        sv.translationY = 0f
    }

    // ---- tombol "Reset UI" di menu power ----

    private fun schedulePowerScan(v: View) {
        val n = v.javaClass.name
        if (n.contains("NotificationShadeWindowView") || n.contains("NavigationBar") ||
            n.contains("StatusBarWindowView") || n.contains("ScreenDecor")) return
        for (delay in longArrayOf(0L, 150L, 400L, 900L)) {
            v.postDelayed({ tryInjectPowerButton(v) }, delay)
        }
        if (Config.pwrDump) v.postDelayed({ dumpTexts(v) }, 600L)
    }

    private fun dumpTexts(v: View) {
        val sb = StringBuilder()
        fun walk(x: View, depth: Int) {
            if (depth > 20 || sb.length > 1500) return
            if (x is TextView && x.text.isNotEmpty()) sb.append(" [").append(x.text).append("]")
            if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i), depth + 1)
        }
        walk(v, 0)
        if (sb.isNotEmpty()) log("window ${v.javaClass.simpleName}:$sb")
    }

    private fun powerWords(ctx: Context): Pair<Set<String>, Set<String>> {
        powerWordsCache?.let { return it }
        val off = HashSet(listOf("power off", "shut down", "matikan", "matikan daya"))
        val rst = HashSet(listOf("restart", "reboot", "mulai ulang", "mulai ulang perangkat"))
        fun add(set: MutableSet<String>, name: String) {
            for (pkg in arrayOf("com.android.systemui", "android")) {
                try {
                    val id = ctx.resources.getIdentifier(name, "string", pkg)
                    if (id != 0) set.add(ctx.getString(id).trim().lowercase())
                } catch (t: Throwable) { }
            }
        }
        add(off, "global_action_power_off")
        add(rst, "global_action_restart")
        val r = Pair<Set<String>, Set<String>>(off, rst)
        powerWordsCache = r
        return r
    }

    private fun findLabel(v: View, depth: Int, words: Set<String>): TextView? {
        if (depth > 20) return null
        if (v is TextView && v.isShown) {
            val t = v.text?.toString()?.trim()?.lowercase()
            if (t != null && t in words) return v
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val r = findLabel(v.getChildAt(i), depth + 1, words)
                if (r != null) return r
            }
        }
        return null
    }

    private fun findRound(v: ViewGroup, depth: Int, d: Float): View? {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c !is TextView && c.width >= 40f * d && c.width <= 130f * d && abs(c.width - c.height) <= 4f * d) return c
            if (c is ViewGroup && depth < 3) findRound(c, depth + 1, d)?.let { return it }
        }
        return null
    }

    private fun tryInjectPowerButton(root: View) {
        try {
            if (!Config.powerBtn || !root.isAttachedToWindow) return
            val g = root as? ViewGroup ?: return
            if (g.findViewWithTag<View>(pwrTag) != null) return
            val (offWords, rstWords) = powerWords(root.context)
            val ref = findLabel(g, 0, rstWords) ?: return
            if (findLabel(g, 0, offWords) == null) return
            if (ref.width == 0 || ref.height == 0) return
            injectResetButton(g, ref)
        } catch (t: Throwable) {
            once("pwrFail") { log("tombol power gagal: $t") }
        }
    }

    private fun injectResetButton(g: ViewGroup, ref: TextView) {
        val host = g as? FrameLayout
        if (host == null) {
            once("pwrNoFrame") { log("tombol power: root ${g.javaClass.name} bukan FrameLayout, dilewati") }
            return
        }
        val ctx = g.context
        val d = ctx.resources.displayMetrics.density
        val dmW = ctx.resources.displayMetrics.widthPixels
        val rl = IntArray(2)
        ref.getLocationOnScreen(rl)

        var item: ViewGroup? = null
        var up = ref.parent as? View
        var steps = 0
        while (up != null && up !== g && steps < 3) {
            if (up is ViewGroup && up.height >= ref.height * 1.8f && up.width < dmW * 0.7f) { item = up; break }
            up = up.parent as? View
            steps++
        }
        var circle = (68f * d).toInt()
        var gap = (12f * d).toInt()
        val iconView = item?.let { findRound(it, 0, d) }
        if (iconView != null) {
            circle = iconView.width
            val cl = IntArray(2)
            iconView.getLocationOnScreen(cl)
            gap = (rl[1] - (cl[1] + iconView.height)).coerceIn((4f * d).toInt(), (40f * d).toInt())
        }
        val rowGap = 30f * d

        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_HORIZONTAL
        box.tag = pwrTag
        box.isClickable = true
        box.addView(ResetUiIconView(ctx), LinearLayout.LayoutParams(circle, circle))

        val lbl = TextView(ctx)
        lbl.text = RESET_UI_LABEL
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_PX, ref.textSize)
        lbl.typeface = ref.typeface
        lbl.setTextColor(ref.textColors)
        lbl.gravity = Gravity.CENTER
        lbl.includeFontPadding = ref.includeFontPadding
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = gap
        box.addView(lbl, lp)

        box.setOnClickListener { requestRestartUi(ctx) }
        box.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }
            false
        }

        host.addView(box, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        placeResetButton(host, box, ref, rowGap)

        val vto = host.viewTreeObserver
        vto.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                try {
                    if (!box.isAttachedToWindow || !ref.isAttachedToWindow) {
                        val o = host.viewTreeObserver
                        if (o.isAlive) o.removeOnPreDrawListener(this)
                        return true
                    }
                    placeResetButton(host, box, ref, rowGap)
                } catch (t: Throwable) { }
                return true
            }
        })
        log("tombol Reset UI dipasang di ${host.javaClass.simpleName} (circle=${circle}px gap=${gap}px)")
    }

    private fun placeResetButton(host: ViewGroup, box: View, ref: View, rowGap: Float) {
        val rl = IntArray(2)
        ref.getLocationOnScreen(rl)
        val hl = IntArray(2)
        host.getLocationOnScreen(hl)
        val w = if (box.width > 0) box.width else box.measuredWidth
        box.translationX = (host.width - w) / 2f - host.paddingLeft
        box.translationY = rl[1] + ref.height + rowGap - hl[1] - host.paddingTop
        var a = 1f
        var v: View? = ref
        while (v != null && v !== host) { a *= v.alpha; v = v.parent as? View }
        box.alpha = a
        box.visibility = if (ref.isShown) View.VISIBLE else View.INVISIBLE
    }

    // Reset System UI: lewat broadcast ke aplikasi modul (root), cadangan: System UI mematikan dirinya sendiri
    private fun requestRestartUi(ctx: Context) {
        log("reset System UI diminta dari menu power")
        try {
            val i = Intent(RESTART_ACTION)
            i.component = ComponentName(MODULE_PKG, "$MODULE_PKG.RestartUiReceiver")
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            ctx.sendBroadcast(i)
        } catch (t: Throwable) {
            log("broadcast reset gagal: $t")
        }
        val fb = Config.restartFallbackMs
        if (fb > 0) {
            Handler(Looper.getMainLooper()).postDelayed({
                log("jalur root tidak menjawab, System UI mematikan dirinya sendiri")
                Process.killProcess(Process.myPid())
            }, fb)
        }
    }

    // ikon tombol: lingkaran kaca dengan panah putar di dalam bingkai layar
    private class ResetUiIconView(ctx: Context) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(46, 255, 255, 255)
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * d
            color = Color.argb(96, 255, 255, 255)
        }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * d
            color = Color.WHITE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val box = RectF()
        private val tri = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val r = min(w, h) / 2f - ring.strokeWidth
            canvas.drawCircle(cx, cy, r, fill)
            canvas.drawCircle(cx, cy, r, ring)

            val half = r * 0.52f
            box.set(cx - half, cy - half, cx + half, cy + half)
            canvas.drawRoundRect(box, r * 0.16f, r * 0.16f, ink)

            val ar = half * 0.52f
            box.set(cx - ar, cy - ar, cx + ar, cy + ar)
            canvas.drawArc(box, -60f, 290f, false, ink)
            val th = Math.toRadians(230.0)
            val ex = cx + ar * cos(th).toFloat()
            val ey = cy + ar * sin(th).toFloat()
            val tx = (-sin(th)).toFloat()
            val ty = cos(th).toFloat()
            val nx = cos(th).toFloat()
            val ny = sin(th).toFloat()
            val hl = 4.6f * d
            val hw = 3.4f * d
            tri.reset()
            tri.moveTo(ex + tx * hl, ey + ty * hl)
            tri.lineTo(ex + nx * hw, ey + ny * hw)
            tri.lineTo(ex - nx * hw, ey - ny * hw)
            tri.close()
            canvas.drawPath(tri, head)
        }
    }

    private fun idName(v: View): String = try {
        if (v.id == View.NO_ID) "none" else v.resources.getResourceEntryName(v.id)
    } catch (t: Throwable) { "0x" + Integer.toHexString(v.id) }

    private fun hook(
        cl: ClassLoader, cls: String, method: String,
        before: ((XC_MethodHook.MethodHookParam) -> Unit)? = null,
        after: ((XC_MethodHook.MethodHookParam) -> Unit)? = null,
    ) {
        try {
            val clazz = XposedHelpers.findClassIfExists(cls, cl)
            if (clazz == null) { log("MISS class $cls"); return }
            val set = XposedBridge.hookAllMethods(clazz, method, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    try { before?.invoke(p) } catch (t: Throwable) { log("err before $method: $t") }
                }
                override fun afterHookedMethod(p: MethodHookParam) {
                    try { after?.invoke(p) } catch (t: Throwable) { log("err after $method: $t") }
                }
            })
            log("hook ${cls.substringAfterLast('.')}.$method -> ${set.size} method(s)")
        } catch (t: Throwable) {
            log("hook fail $cls.$method: $t")
        }
    }

    private fun once(key: String, block: () -> Unit) { if (dumped.add(key)) block() }

    private fun logT(key: String, msg: String, discrete: Boolean = false) {
        val now = System.currentTimeMillis()
        val last = lastLog[key] ?: 0L
        val changed = lastMsg[key] != msg
        if ((discrete && changed) || now - last >= 250) {
            lastLog[key] = now
            lastMsg[key] = msg
            log("$key: $msg")
        }
    }

    private fun log(msg: String) {
        XposedBridge.log("$tag $msg")
        android.util.Log.i("IOSLock", msg)
    }
}
