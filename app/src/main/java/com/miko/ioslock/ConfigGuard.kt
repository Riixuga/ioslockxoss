package com.miko.ioslock

import android.content.Context
import android.os.SystemClock
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

object Config {
    private val cache = ConcurrentHashMap<String, Pair<Long, String>>()

    private fun prop(key: String): String {
        val now = System.currentTimeMillis()
        cache[key]?.let { if (now - it.first < 400) return it.second }
        val v = try {
            XposedHelpers.callStaticMethod(
                Class.forName("android.os.SystemProperties"), "get", key, ""
            ) as? String ?: ""
        } catch (t: Throwable) { "" }
        cache[key] = now to v
        return v
    }

    // Menyala otomatis; matikan dengan: setprop debug.ioslock.gesture 0
    val gesture: Boolean get() = !Guard.safe && prop("debug.ioslock.gesture") != "0"
    // jam wallpaper dikunci tinggi saat diam, kecil di keadaan 3
    val gearForce: Boolean get() = prop("debug.ioslock.gearforce") != "0"
    val gearAt: Float get() = prop("debug.ioslock.gearat").toFloatOrNull() ?: 0.3f

    // ---- animasi (v0.50) ----
    // pengali durasi semua animasi lepas-jari (1 = bawaan v0.50, 1.3 = lebih lambat, 0.8 = lebih cepat)
    val animScale: Float get() = (prop("debug.ioslock.animscale").toFloatOrNull() ?: 1f).coerceIn(0.3f, 3f)
    // redaman pegas: makin kecil makin memantul. 0.68 = pantulan ~5% (sedikit bouncy), 0.5 = ~16%, 1 = tanpa pantulan
    val springDamp: Float get() = (prop("debug.ioslock.springdamp").toFloatOrNull() ?: 0.68f).coerceIn(0.35f, 1f)
    // efek jelly: kartu sedikit memanjang searah gerak saat animasi (0 = mati, 1 = bawaan, 2 = lebih kuat)
    val jelly: Float get() = (prop("debug.ioslock.jelly").toFloatOrNull() ?: 1f).coerceIn(0f, 3f)
    // 1 = catat tiap frame ke logcat. Default mati supaya System UI tidak berat.
    val verbose: Boolean get() = prop("debug.ioslock.verbose") == "1"

    // kartu non-baris di stack (mis. kartu record layar / flashlight milik sistem) ikut ditata sebagai kartu
    // (matikan: setprop debug.ioslock.extracards 0). extraclass = potongan nama class yang dipaksa dianggap kartu,
    // dipisah koma (mis. setprop debug.ioslock.extraclass HighPriority,Ongoing)
    val extraCards: Boolean get() = prop("debug.ioslock.extracards") != "0"
    val extraClass: List<String> get() = prop("debug.ioslock.extraclass").split(',').map { it.trim() }.filter { it.isNotEmpty() }

    // mode stabil kartu (anti flick). Matikan untuk membandingkan perilaku lama: setprop debug.ioslock.stable 0
    val stable: Boolean get() = prop("debug.ioslock.stable") != "0"

    // posisi bagian atas kartu teratas (0..1 tinggi layar): keadaan 2 dan keadaan 3
    val restFrac: Float get() = prop("debug.ioslock.restfrac").toFloatOrNull() ?: 0.575f
    val smallFrac: Float get() = prop("debug.ioslock.smallfrac").toFloatOrNull() ?: 0.345f
    // batas bawah daftar kartu keadaan 3 (di atas fingerprint dan teks bawah)
    val listBottomFrac: Float get() = prop("debug.ioslock.listbottom").toFloatOrNull() ?: 0.865f
    // keadaan 2: posisi tepi bawah tumpukan (garis merah). Default sama dengan listBottomFrac
    val bottom2Frac: Float get() = prop("debug.ioslock.bottom2").toFloatOrNull() ?: listBottomFrac
    // pita tidak boleh lebih tebal dari sekian kali tinggi kartu
    val peekMaxFrac: Float get() = prop("debug.ioslock.peekmaxfrac").toFloatOrNull() ?: 0.9f
    // ketebalan minimal sebuah kartu yang menumpuk (dp)
    val minPeekDp: Float get() = prop("debug.ioslock.minpeekdp").toFloatOrNull() ?: 12f
    // meluncur tambahan saat kartu muncul; 0 = kartu keluar dari dasar tumpukan saja
    val slideDp: Float get() = prop("debug.ioslock.slidedp").toFloatOrNull() ?: 0f
    // animasi buka tumpukan (keadaan 1 -> 2): kartu keluar dari satu titik asal (pil)
    // originFrac dan openScale hanya dipakai kalau pil dimatikan
    val originFrac: Float get() = prop("debug.ioslock.originfrac").toFloatOrNull() ?: 0.855f
    val openStagger: Float get() = prop("debug.ioslock.openstagger").toFloatOrNull() ?: 0.16f
    val openScale: Float get() = prop("debug.ioslock.openscale").toFloatOrNull() ?: 0.55f
    // isi kartu ikut tumbuh saat dibuka dari kapsul (matikan: setprop debug.ioslock.opengrow 0)
    val openGrow: Boolean get() = prop("debug.ioslock.opengrow") != "0"
    val openContentMin: Float get() = prop("debug.ioslock.opencontentmin").toFloatOrNull() ?: 0.3f
    // kecepatan buka kartu 1 relatif terhadap kartu lain
    val firstSpeed: Float get() = prop("debug.ioslock.firstspeed").toFloatOrNull() ?: 1f
    val openDepthDp: Float get() = prop("debug.ioslock.opendepth").toFloatOrNull() ?: 6f
    // kartu muncul bertahap (fade in) saat Notification Center dibuka (matikan: setprop debug.ioslock.openfade 0)
    val openFade: Boolean get() = prop("debug.ioslock.openfade") != "0"
    val openFadeFrom: Float get() = prop("debug.ioslock.openfadefrom").toFloatOrNull() ?: 0f
    // fade kartu 1 dan 2 terhubung dengan fade pil
    val cardFadeFrom: Float get() = prop("debug.ioslock.cardfadefrom").toFloatOrNull() ?: pillFadeFrom
    val cardFadeTo: Float get() = prop("debug.ioslock.cardfadeto").toFloatOrNull() ?: pillFadeTo
    // kartu 3 dst. memudar masuk lebih lambat dan bergantian
    val backFadeDelay: Float get() = prop("debug.ioslock.backfadedelay").toFloatOrNull() ?: 0.08f
    val backFadeStep: Float get() = prop("debug.ioslock.backfadestep").toFloatOrNull() ?: 0.04f
    // kartu media player (mode media saja) ikut fade-in terhubung dengan pil (matikan: setprop debug.ioslock.mediafade 0)
    val mediaOpenFade: Boolean get() = prop("debug.ioslock.mediafade") != "0"
    // keadaan 2 -> 3: kartu ke-4 dan seterusnya tetap di posisi awal sampai kartu di depannya mencapai lockAt
    val lockAt: Float get() = prop("debug.ioslock.lockat").toFloatOrNull() ?: 0.5f
    // keadaan 2: jumlah kartu penuh (kartu depan), batas maksimum
    val full2: Int get() = prop("debug.ioslock.full2").toIntOrNull() ?: 3
    // keadaan 2: jumlah pita tumpukan (dipakai kalau dockstack2 0)
    val bands2: Int get() = prop("debug.ioslock.bands2").toIntOrNull() ?: 2
    // keadaan 2: kalau jumlah kartu <= noStack2, tumpukan dihilangkan. 0 = selalu menumpuk
    val noStack2: Int get() = prop("debug.ioslock.nostack2").toIntOrNull() ?: 0
    val gap2Dp: Float get() = prop("debug.ioslock.gap2dp").toFloatOrNull() ?: 10f
    // keadaan 2: skala kartu depan pada mode dock (1 = normal)
    val front2Scale: Float get() = prop("debug.ioslock.front2scale").toFloatOrNull() ?: 1f
    // keadaan 2: mode dock (kartu di belakang kartu penuh menumpuk seperti stage 3). Matikan: setprop debug.ioslock.dockstack2 0
    val dockStack2: Boolean get() = prop("debug.ioslock.dockstack2") == "1"
    // 4 keadaan (dengan state tengah) hanya untuk Stack 2 (preset 2); Stack 1 pakai 3 keadaan
    val stack4State: Boolean get() = prop("debug.ioslock.stack4state") == "1"
    // keadaan 2: jarak antar kartu penuh boleh negatif sampai sekian dp
    val overlap2Dp: Float get() = prop("debug.ioslock.overlap2dp").toFloatOrNull() ?: 12f
    // keadaan 3: jarak antar kartu, tinggi dan skala tumpukan bawah (dock)
    val gap3Dp: Float get() = prop("debug.ioslock.gap3dp").toFloatOrNull() ?: 8f
    val dockDp: Float get() = prop("debug.ioslock.dockdp").toFloatOrNull() ?: 30f
    val dockScale: Float get() = prop("debug.ioslock.dockscale").toFloatOrNull() ?: 0.12f
    val dockRefDp: Float get() = prop("debug.ioslock.dockrefdp").toFloatOrNull() ?: 240f
    // buka batas jumlah notifikasi yang ditampilkan sistem di lockscreen (matikan: setprop debug.ioslock.unlimit 0)
    val unlimit: Boolean get() = prop("debug.ioslock.unlimit") != "0"
    // slider scroll keadaan 3: lebar (dp), tampil/hilang (ms)
    val sliderDp: Float get() = prop("debug.ioslock.sliderdp").toFloatOrNull() ?: 4f
    val sliderHideMs: Long get() = prop("debug.ioslock.sliderhidems").toLongOrNull() ?: 900L
    val sliderFadeInMs: Long get() = prop("debug.ioslock.sliderfadein").toLongOrNull() ?: 150L
    val sliderFadeOutMs: Long get() = prop("debug.ioslock.sliderfadeout").toLongOrNull() ?: 350L
    // keadaan 3: fade atas daftar (dp) dan kegelapan wallpaper
    val topFadeDp: Float get() = prop("debug.ioslock.topfade").toFloatOrNull() ?: 44f
    val dimAlpha: Float get() = prop("debug.ioslock.dim").toFloatOrNull() ?: 0.28f
    // dim wallpaper keadaan 3 (matikan: setprop debug.ioslock.dimon 0)
    val dimOn: Boolean get() = !Guard.noDim && prop("debug.ioslock.dimon") != "0"
    // blur notifikasi XOS untuk pil (matikan: setprop debug.ioslock.xosblur 0)
    val xosBlur: Boolean get() = !Guard.noXosBlur && prop("debug.ioslock.xosblur") != "0"
    // pengaman crash System UI (matikan: setprop debug.ioslock.noguard 1)
    val guardOff: Boolean get() = prop("debug.ioslock.noguard") == "1"
    // judul lagu di pil yang tidak muat: tahan di awal, geser dengan kecepatan sekian dp/detik
    val marqueeHoldMs: Long get() = prop("debug.ioslock.marqueehold").toLongOrNull() ?: 1500L
    val marqueeDpSec: Float get() = prop("debug.ioslock.marqueespeed").toFloatOrNull() ?: 34f
    // swipe naik keadaan 2 -> 3: kartu keluar dari tumpukan satu per satu
    val stagger: Float get() = prop("debug.ioslock.stagger").toFloatOrNull() ?: 0.36f
    // tiap pita tumpukan lebih tipis dari pita di depannya, dan pengecilan skala tiap pita
    val bandDecay: Float get() = prop("debug.ioslock.banddecay").toFloatOrNull() ?: 0.85f
    val scaleStep: Float get() = prop("debug.ioslock.scalestep").toFloatOrNull() ?: 0.035f
    // posisi teks "N Notifications", dan apakah tetap tampil saat kartu muncul
    val countFrac: Float get() = prop("debug.ioslock.countfrac").toFloatOrNull() ?: 0.845f
    // keadaan 2: garis merah tumpukan (tepi bawah kartu belakang). Berdiri sendiri, tidak ikut
    // posisi pil, jadi menggeser pil tidak menggeser kartu di belakang kartu 1.
    val deckFrac: Float get() = prop("debug.ioslock.deckfrac").toFloatOrNull() ?: 0.845f
    val countAlways: Boolean get() = prop("debug.ioslock.countalways") == "1"
    // teks "Notification Center": jarak dari tepi kiri (dp) dan ukuran (sp)
    val labelLeftDp: Float get() = prop("debug.ioslock.labelleftdp").toFloatOrNull() ?: 28f
    val labelSp: Float get() = prop("debug.ioslock.labelsp").toFloatOrNull() ?: 15f
    // tampilkan teks "Notification Center" (matikan: setprop debug.ioslock.labels 0)
    val labels: Boolean get() { val r = prop("debug.ioslock.labels"); return r == "" || r != "0" }
    // skala pil (beserta teksnya)
    val pillScale: Float get() = (prop("debug.ioslock.pillscale").toFloatOrNull() ?: 1f).coerceIn(0.7f, 1.4f)

    // pil kaca (blur) di belakang teks "N Notifications" (matikan: setprop debug.ioslock.pill 0)
    val pillOn: Boolean get() = prop("debug.ioslock.pill") != "0"
    // ujung pil yang menunjuk ke tumpukan notifikasi (matikan: setprop debug.ioslock.pilltip 0)
    val pillTip: Boolean get() = prop("debug.ioslock.pilltip") != "0"
    // panjang ujung pil (dp)
    val pillTipDp: Float get() = prop("debug.ioslock.pilltipdp").toFloatOrNull() ?: 9f
    // radius blur (px) dan tint putih (alpha 0..255) pil
    val pillBlurPx: Float get() = prop("debug.ioslock.pillblur").toFloatOrNull() ?: 60f
    val pillTintA: Int get() = prop("debug.ioslock.pilltint").toIntOrNull() ?: 56
    // jarak teks ke tepi pil: kiri-kanan dan atas-bawah (dp)
    val pillPadHDp: Float get() = prop("debug.ioslock.pillpadh").toFloatOrNull() ?: 16f
    val pillPadVDp: Float get() = prop("debug.ioslock.pillpadv").toFloatOrNull() ?: 7f
    // radius sudut pil (dp). Negatif = bulat penuh
    val pillRadiusDp: Float get() = prop("debug.ioslock.pillradius").toFloatOrNull() ?: -1f
    // border kaca pil: lebar (dp) dan kekuatan kilau tepi (alpha 0..255)
    val pillBorderDp: Float get() = prop("debug.ioslock.pillborder").toFloatOrNull() ?: 1f
    val pillBorderA: Int get() = prop("debug.ioslock.pillbordera").toIntOrNull() ?: 110
    // lebar pil saat halaman mini media player aktif (dp)
    val pillMediaDp: Float get() = prop("debug.ioslock.pillmediaw").toFloatOrNull() ?: 208f
    // animasi pil saat masuk keadaan 2: membesar sedikit, naik sedikit, lalu memudar
    val pillGrowEnd: Float get() = prop("debug.ioslock.pillgrowend").toFloatOrNull() ?: 0.4f
    val pillFadeFrom: Float get() = prop("debug.ioslock.pillfadefrom").toFloatOrNull() ?: 0.1f
    val pillFadeTo: Float get() = prop("debug.ioslock.pillfadeto").toFloatOrNull() ?: 0.45f
    val pillGrowScale: Float get() = prop("debug.ioslock.pillgrowscale").toFloatOrNull() ?: 0.14f
    val pillRiseDp: Float get() = prop("debug.ioslock.pillrise").toFloatOrNull() ?: 14f
    // pil memantul dan goyang cair saat kembali muncul setelah menutup
    val pillBounce: Float get() = prop("debug.ioslock.pillbounce").toFloatOrNull() ?: 0.13f
    val pillBounceHz: Float get() = prop("debug.ioslock.pillbouncehz").toFloatOrNull() ?: 2.6f
    val pillBounceDamp: Float get() = prop("debug.ioslock.pillbouncedamp").toFloatOrNull() ?: 4.5f
    val pillBounceAt: Float get() = prop("debug.ioslock.pillbounceat").toFloatOrNull() ?: 0.3f
    // karet di ujung daftar: jarak dorong (dp), pepat maksimum, pelebaran, dan pantulan saat dilepas
    val overBounce: Boolean get() = prop("debug.ioslock.overbounce") != "0"
    val overMaxDp: Float get() = prop("debug.ioslock.overmax").toFloatOrNull() ?: 64f
    val overSquish: Float get() = prop("debug.ioslock.oversquish").toFloatOrNull() ?: 0.15f
    val overWide: Float get() = prop("debug.ioslock.overwide").toFloatOrNull() ?: 0.25f
    val overHz: Float get() = prop("debug.ioslock.overhz").toFloatOrNull() ?: 1.9f
    val overDamp: Float get() = prop("debug.ioslock.overdamp").toFloatOrNull() ?: 4.2f
    // zona geser pil dimulai dari fraksi tinggi layar ini
    val pillZoneTopFrac: Float get() = prop("debug.ioslock.pillzonetop").toFloatOrNull() ?: 0.15f
    // media player dipisah dari notification center (matikan: setprop debug.ioslock.splitmedia 0)
    val splitMedia: Boolean get() = prop("debug.ioslock.splitmedia") != "0"
    // offset tambahan kartu media di mode media saja (dp)
    val soloDownDp: Float get() = prop("debug.ioslock.solodown").toFloatOrNull() ?: 0f
    // faktor fling daftar keadaan 3 (0 = tanpa fling)
    val flingFactor: Float get() = prop("debug.ioslock.fling").toFloatOrNull() ?: 0.22f
    // 1 = catat background tiap bagian kartu notifikasi
    val cardBgDump: Boolean get() = prop("debug.ioslock.cardbgdump") != "0"

    // jarak swipe tiap tahap (dp)
    val rangeDp: Float get() = prop("debug.ioslock.rangedp").toFloatOrNull() ?: 150f
    // kecepatan swipe (dp/detik) yang dianggap "lempar"; openAt = jarak minimal untuk membuka
    val flingOpenDpS: Float get() = prop("debug.ioslock.flingopen").toFloatOrNull() ?: 450f
    val openAt: Float get() = prop("debug.ioslock.openat").toFloatOrNull() ?: 0.2f
    // bentuk dock saat dibuka: kartu berawal sebulat pil (matikan: setprop debug.ioslock.morph 0)
    val morph: Boolean get() = prop("debug.ioslock.morph") != "0"
    val cardRadiusDp: Float get() = prop("debug.ioslock.cardradiusdp").toFloatOrNull() ?: 22f
    val stage2Dp: Float get() = prop("debug.ioslock.stage2dp").toFloatOrNull() ?: 100f
    val bottomZoneDp: Float get() = prop("debug.ioslock.bottomdp").toFloatOrNull() ?: 120f

    // tombol "Reset UI" di menu power. Default MATI (setprop debug.ioslock.powerbtn 1)
    val powerBtn: Boolean get() = !Guard.safe && prop("debug.ioslock.powerbtn") == "1"
    // 1 = catat semua teks di tiap window baru
    val pwrDump: Boolean get() = prop("debug.ioslock.pwrdump") == "1"
    // kalau jalur root tidak mematikan System UI dalam sekian ms, System UI mematikan dirinya sendiri
    val restartFallbackMs: Long get() = prop("debug.ioslock.restartfallback").toLongOrNull() ?: 2000L
}

/**
 * Pengaman crash System UI.
 * - Mencatat setiap crash System UI (stack trace) ke files/ioslock_crash.txt.
 * - Crash yang mencurigakan dihitung. Setelah 1 crash: efek berisiko (dim dan blur XOS pil) dimatikan 24 jam.
 *   Setelah 2 crash dalam 15 menit: seluruh modul diam 15 menit, supaya crash loop terputus.
 * Matikan pengaman: setprop debug.ioslock.noguard 1
 */
object Guard {
    @Volatile var safe = false
    @Volatile var noDim = false
    @Volatile var noXosBlur = false
    @Volatile private var lastEngaged = 0L
    @Volatile private var ready = false
    @Volatile private var handlerSet = false
    private var dir: File? = null

    fun engaged() { lastEngaged = SystemClock.uptimeMillis() }

    fun init(ctx: Context) {
        if (ready) return
        ready = true
        try {
            dir = ctx.filesDir
            evaluate()
            installHandler()
        } catch (t: Throwable) { }
    }

    private fun stateFile(): File? = dir?.let { File(it, "ioslock_guard.txt") }

    private fun readState(): MutableMap<String, String> {
        val m = HashMap<String, String>()
        try {
            val f = stateFile()
            if (f != null && f.isFile) {
                for (line in f.readLines()) {
                    val i = line.indexOf('=')
                    if (i > 0) m[line.substring(0, i)] = line.substring(i + 1)
                }
            }
        } catch (t: Throwable) { }
        return m
    }

    private fun writeState(m: Map<String, String>) {
        try {
            val f = stateFile() ?: return
            f.writeText(m.entries.joinToString("\n") { it.key + "=" + it.value } + "\n")
        } catch (t: Throwable) { }
    }

    private fun evaluate() {
        if (Config.guardOff) {
            safe = false; noDim = false; noXosBlur = false
            return
        }
        val st = readState()
        val now = System.currentTimeMillis()
        val crashes = (st["crashes"] ?: "").split(',').mapNotNull { it.toLongOrNull() }
            .filter { it <= now && now - it < 15L * 60_000L }
        safe = (st["safe_until"]?.toLongOrNull() ?: 0L) > now
        noDim = (st["no_dim_until"]?.toLongOrNull() ?: 0L) > now
        noXosBlur = (st["no_blur_until"]?.toLongOrNull() ?: 0L) > now
        var changed = false
        if (crashes.isNotEmpty() && (!noDim || !noXosBlur)) {
            st["no_dim_until"] = (now + 24L * 3600_000L).toString()
            st["no_blur_until"] = (now + 24L * 3600_000L).toString()
            noDim = true
            noXosBlur = true
            changed = true
        }
        if (crashes.size >= 2 && !safe) {
            st["safe_until"] = (now + 15L * 60_000L).toString()
            safe = true
            changed = true
        }
        if (changed) writeState(st)
        XposedBridge.log("[IOSLock] guard: crashes=${crashes.size} safe=$safe noDim=$noDim noXosBlur=$noXosBlur")
    }

    private fun installHandler() {
        if (handlerSet) return
        handlerSet = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, ex ->
            try { onCrash(ex, th) } catch (_: Throwable) { }
            if (prev != null) prev.uncaughtException(th, ex)
        }
    }

    private fun onCrash(e: Throwable, th: Thread?) {
        val d = dir ?: return
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val trace = sw.toString()
        val now = System.currentTimeMillis()
        val engagedRecently = lastEngaged != 0L && SystemClock.uptimeMillis() - lastEngaged < 20_000L
        val suspect = trace.contains("com.miko.ioslock") || trace.contains("DepthUtil") || engagedRecently
        val entry = "[" + Date(now) + "] thread=" + th?.name + " suspect=" + suspect + "\n" + trace + "\n"
        val f = File(d, "ioslock_crash.txt")
        val old = if (f.isFile) f.readText() else ""
        f.writeText((old + entry).takeLast(60_000))
        if (suspect && !Config.guardOff) {
            val st = readState()
            val list = (st["crashes"] ?: "").split(',').mapNotNull { it.toLongOrNull() }.toMutableList()
            list.add(now)
            st["crashes"] = list.takeLast(10).joinToString(",")
            writeState(st)
        }
    }
}
