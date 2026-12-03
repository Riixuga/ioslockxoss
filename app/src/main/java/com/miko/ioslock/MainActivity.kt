package com.miko.ioslock

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var pal: Pal
    private var lang = Strings.EN
    private var builtLang = ""

    private val main = Handler(Looper.getMainLooper())
    private var pendingApply: Runnable? = null

    private var rootText: TextView? = null
    private var rootDot: View? = null
    private var preview: PhonePreviewView? = null
    private var valueText: TextView? = null
    private var slider: GradientSlider? = null
    private var sizeSlider: GradientSlider? = null
    private var sizeText: TextView? = null

    private fun s(key: String) = Strings.get(lang, key)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = palette()
        lang = AppPrefs.lang(this)
        builtLang = lang
        setContentView(buildUi())
        setupWindow(this, pal)
        // tab pembuka + catatan pembaruan (hanya saat aplikasi benar-benar baru dibuka, bukan saat recreate)
        if (savedInstanceState == null) window.decorView.post { showStartupSheets() }
    }

    private fun showStartupSheets() {
        if (isFinishing || isDestroyed) return
        val needNotice = !AppPrefs.noticeSeen(this)
        val needNotes = AppPrefs.whatsNewSeen(this) != AppInfo.VERSION
        if (needNotice) {
            AppPrefs.setNoticeSeen(this, true)
            showFreeNotice(this, pal, lang) { if (needNotes) showNotes() }
        } else if (needNotes) {
            showNotes()
        }
    }

    private fun showNotes() {
        if (isFinishing || isDestroyed) return
        AppPrefs.setWhatsNewSeen(this, AppInfo.VERSION)
        showWhatsNew(this, pal, lang)
    }

    override fun onResume() {
        super.onResume()
        if (AppPrefs.lang(this) != builtLang) {
            recreate()
            return
        }
        checkRoot()
    }

    override fun onDestroy() {
        pendingApply?.let { main.removeCallbacks(it) }
        super.onDestroy()
    }

    // ---- root ----

    private fun setRootState(state: Int) {
        // 0 = memeriksa, 1 = ada, 2 = tidak ada
        val dot = rootDot?.background as? GradientDrawable
        when (state) {
            1 -> {
                rootText?.text = s("root_ok")
                dot?.setColor(0xFF2EE6A6.toInt())
            }
            2 -> {
                rootText?.text = s("root_no")
                dot?.setColor(0xFFFF6B81.toInt())
            }
            else -> {
                rootText?.text = s("root_checking")
                dot?.setColor(0xFFFFC857.toInt())
            }
        }
    }

    private var rootOk = false

    private fun checkRoot() {
        if (rootOk) {
            setRootState(1)
            return
        }
        setRootState(0)
        RootUtil.check { ok ->
            if (isFinishing || isDestroyed) return@check
            rootOk = ok
            setRootState(if (ok) 1 else 2)
            // sinkronkan pengaturan ke System UI (mis. setelah reboot)
            if (ok) RootUtil.applyAll(this)
        }
    }

    /** Terapkan pengaturan ke System UI. immediate = true kalau tidak perlu menunggu (slider dilepas, toggle). */
    private fun scheduleApply(immediate: Boolean) {
        pendingApply?.let { main.removeCallbacks(it) }
        val r = Runnable {
            RootUtil.applyAll(this) { ok ->
                if (!ok && !isFinishing && !isDestroyed) {
                    setRootState(2)
                    Toast.makeText(this, s("root_needed"), Toast.LENGTH_SHORT).show()
                }
            }
        }
        pendingApply = r
        main.postDelayed(r, if (immediate) 0L else 140L)
    }

    // ---- tampilan ----

    private fun buildUi(): View {
        val root = FrameLayout(this)
        root.layoutDirection = layoutDirOf(lang)

        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val header = buildHeader()
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPaddingRelative(dp(16), dp(4), dp(16), dp(28))
        body.addView(sectionLabel(this, pal, s("sec_power")))
        body.addView(buildPowerCard())
        body.addView(sectionLabel(this, pal, s("sec_pill")))
        body.addView(buildPillCard())
        body.addView(sectionLabel(this, pal, s("sec_effects")))
        body.addView(buildEffectsCard())
        body.addView(sectionLabel(this, pal, s("sec_more")))
        body.addView(buildMoreCard())
        body.addView(buildFooter())

        col.addView(header, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(body, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val headerPad = header.paddingTop
        onInsets(root) { top, bottom ->
            header.setPaddingRelative(dp(20), headerPad + top, dp(20), dp(24))
            body.setPaddingRelative(dp(16), dp(4), dp(16), dp(28) + bottom)
        }
        return root
    }

    private fun buildHeader(): LinearLayout {
        val h = LinearLayout(this)
        h.orientation = LinearLayout.VERTICAL
        h.background = HeaderDrawable(dpf(30f))
        h.setPaddingRelative(dp(20), dp(18), dp(20), dp(24))

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        val logo = FrameLayout(this)
        val logoBg = GradientDrawable()
        logoBg.cornerRadius = dpf(15f)
        logoBg.setColor(0x33FFFFFF)
        logoBg.setStroke(dp(1), 0x55FFFFFF)
        logo.background = logoBg
        logo.addView(IconView(this, IconView.PILL, Color.WHITE), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        top.addView(logo, lpv(dp(46), dp(46)).m(0, 0, dp(12), 0))

        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        titles.addView(tv(this, "IOSLock", 23f, Color.WHITE, true))
        titles.addView(tv(this, s("subtitle"), 12.5f, 0xDDFFFFFF.toInt()).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(2), 0, 0)
        })
        top.addView(titles, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // tombol Reset UI sekarang berupa ikon, di samping tombol pengaturan bahasa
        top.addView(
            headerIconButton(this, IconView.RESET, s("restart_cd")) { showRestartConfirm(this, pal, lang) },
            lpv(dp(42), dp(42)).m(dp(8), 0, 0, 0)
        )
        top.addView(
            headerIconButton(this, IconView.GEAR, s("settings")) {
                showLanguageSheet(this, pal, lang) { recreate() }
            },
            lpv(dp(42), dp(42)).m(dp(8), 0, 0, 0)
        )
        h.addView(top, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // status root + versi
        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        chips.gravity = Gravity.CENTER_VERTICAL

        val status = LinearLayout(this)
        status.orientation = LinearLayout.HORIZONTAL
        status.gravity = Gravity.CENTER_VERTICAL
        val sbg = GradientDrawable()
        sbg.cornerRadius = dpf(20f)
        sbg.setColor(0x2EFFFFFF)
        status.background = sbg
        status.setPaddingRelative(dp(12), dp(7), dp(14), dp(7))
        val dot = View(this)
        val dotBg = GradientDrawable()
        dotBg.shape = GradientDrawable.OVAL
        dotBg.setColor(0xFFFFC857.toInt())
        dot.background = dotBg
        rootDot = dot
        status.addView(dot, lpv(dp(9), dp(9)).m(0, 0, dp(8), 0))
        val st = tv(this, s("root_checking"), 12.5f, Color.WHITE, true)
        rootText = st
        status.addView(st)
        chips.addView(status, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        chips.addView(View(this), lpv(0, 1, 1f))

        val ver = tv(this, "v" + AppInfo.VERSION, 12.5f, Color.WHITE, true)
        val vbg = GradientDrawable()
        vbg.cornerRadius = dpf(20f)
        vbg.setColor(0x2EFFFFFF)
        ver.background = vbg
        ver.setPaddingRelative(dp(12), dp(7), dp(12), dp(7))
        chips.addView(ver, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(dp(8), 0, 0, 0))

        h.addView(chips, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(20), 0, 0))
        return h
    }

    private fun buildPowerCard(): View {
        val card = cardView(this, pal)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
        row.background = rippleOf(pal, null)
        row.isClickable = true

        row.addView(badgeView(this, IconView.POWER, 44), lpv(dp(44), dp(44)).m(0, 0, dp(14), 0))

        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(tv(this, s("powerbtn_title"), 16f, pal.text, true))
        texts.addView(tv(this, s("powerbtn_desc"), 13f, pal.sub).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(3), 0, 0)
        })
        row.addView(texts, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(12), 0))

        val toggle = ToggleView(this, pal)
        toggle.contentDescription = s("powerbtn_title")
        toggle.setChecked(AppPrefs.powerBtn(this), user = false, animate = false)
        toggle.onChange = { on ->
            AppPrefs.setPowerBtn(this, on)
            scheduleApply(true)
        }
        row.addView(toggle, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setOnClickListener { toggle.toggle() }

        card.addView(row, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun fracText(f: Float): String = String.format(Locale.US, "%.1f%%", f * 100f)

    private fun buildPillCard(): View {
        val card = cardView(this, pal)
        val pad = LinearLayout(this)
        pad.orientation = LinearLayout.VERTICAL
        pad.setPaddingRelative(dp(16), dp(16), dp(16), dp(10))

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL

        val pv = PhonePreviewView(this)
        preview = pv
        top.addView(pv, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, 0, dp(16), 0))

        val side = LinearLayout(this)
        side.orientation = LinearLayout.VERTICAL
        side.addView(tv(this, s("pill_title"), 16f, pal.text, true))
        side.addView(tv(this, s("pill_desc"), 13f, pal.sub).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(4), 0, 0)
        })
        side.addView(View(this), lpv(1, 0, 1f))
        side.addView(tv(this, s("pill_position"), 12.5f, pal.sub, true))
        val vt = tv(this, "", 30f, pal.accent, true)
        valueText = vt
        side.addView(vt)
        val reset = textButton(this, pal, s("pill_default"))
        val rbg = GradientDrawable()
        rbg.cornerRadius = dpf(18f)
        rbg.setColor(pal.chip)
        reset.background = rippleOf(pal, rbg)
        side.addView(reset, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(8), 0, 0))
        top.addView(side, lpv(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        pad.addView(top, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val sl = GradientSlider(this, pal)
        slider = sl
        val range = AppPrefs.PILL_MAX - AppPrefs.PILL_MIN
        val startFrac = AppPrefs.pillFrac(this)
        sl.value = (startFrac - AppPrefs.PILL_MIN) / range
        pv.frac = startFrac
        vt.text = fracText(startFrac)
        sl.onChange = { v, done ->
            val f = (Math.round((AppPrefs.PILL_MIN + v * range) * 200f) / 200f)
                .coerceIn(AppPrefs.PILL_MIN, AppPrefs.PILL_MAX)
            pv.frac = f
            vt.text = fracText(f)
            AppPrefs.setPillFrac(this, f)
            scheduleApply(done)
        }
        pad.addView(sl, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(10), 0, 0))

        val ends = LinearLayout(this)
        ends.orientation = LinearLayout.HORIZONTAL
        ends.addView(tv(this, fracText(AppPrefs.PILL_MIN), 11.5f, pal.sub), lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ends.addView(tv(this, fracText(AppPrefs.PILL_MAX), 11.5f, pal.sub))
        ends.setPaddingRelative(dp(4), 0, dp(4), 0)
        pad.addView(ends, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // slider ukuran pil (beserta teksnya)
        pad.addView(tv(this, s("pill_size"), 12.5f, pal.sub, true).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(10), 0, dp(4))
        })
        val ssl = GradientSlider(this, pal)
        sizeSlider = ssl
        val sizeRange = AppPrefs.PILL_SCALE_MAX - AppPrefs.PILL_SCALE_MIN
        val startSize = AppPrefs.pillScale(this)
        ssl.value = (startSize - AppPrefs.PILL_SCALE_MIN) / sizeRange
        sizeText = tv(this, String.format(Locale.US, "%.2fx", startSize), 14f, pal.accent, true)
        val sizeRow = LinearLayout(this)
        sizeRow.orientation = LinearLayout.HORIZONTAL
        sizeRow.gravity = Gravity.CENTER_VERTICAL
        sizeRow.addView(ssl, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sizeRow.addView(sizeText, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(dp(8), 0, 0, 0))
        pad.addView(sizeRow, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(6), 0, 0))
        ssl.onChange = { v, done ->
            val sc = (AppPrefs.PILL_SCALE_MIN + v * sizeRange).coerceIn(AppPrefs.PILL_SCALE_MIN, AppPrefs.PILL_SCALE_MAX)
            val r = (Math.round(sc * 100f) / 100f)
            sizeText?.text = String.format(Locale.US, "%.2fx", r)
            AppPrefs.setPillScale(this, r)
            scheduleApply(done)
        }

        reset.setOnClickListener {
            val d = AppPrefs.PILL_DEFAULT
            sl.value = (d - AppPrefs.PILL_MIN) / range
            pv.frac = d
            vt.text = fracText(d)
            AppPrefs.setPillFrac(this, d)
            scheduleApply(true)
        }

        card.addView(pad, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildEffectsCard(): View {
        val card = cardView(this, pal)
        // toggle teks Notification Center
        val row1 = LinearLayout(this)
        row1.orientation = LinearLayout.HORIZONTAL
        row1.gravity = Gravity.CENTER_VERTICAL
        row1.setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        row1.background = rippleOf(pal, null)
        val t1 = LinearLayout(this)
        t1.orientation = LinearLayout.VERTICAL
        t1.addView(tv(this, s("notif_center_text"), 16f, pal.text, true))
        t1.addView(tv(this, s("pill_desc"), 13f, pal.sub).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(2), 0, 0)
        })
        row1.addView(t1, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(12), 0))
        val tog1 = ToggleView(this, pal)
        tog1.setChecked(AppPrefs.showNotifCenter(this), user = false, animate = false)
        tog1.onChange = { on ->
            AppPrefs.setShowNotifCenter(this, on)
            scheduleApply(true)
        }
        row1.addView(tog1, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row1.setOnClickListener { tog1.toggle() }
        card.addView(row1, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(dividerView(this, pal, 70))

        // pilihan gaya animasi dock: original vs tumpuk gaya ios
        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.gravity = Gravity.CENTER_VERTICAL
        row2.setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        row2.background = rippleOf(pal, null)
        val t2 = LinearLayout(this)
        t2.orientation = LinearLayout.VERTICAL
        t2.addView(tv(this, s("dock_style"), 16f, pal.text, true))
        t2.addView(tv(this, s("dock_style_ios"), 13f, pal.sub).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(2), 0, 0)
        })
        row2.addView(t2, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(12), 0))
        val tog2 = ToggleView(this, pal)
        tog2.setChecked(AppPrefs.dockIos(this), user = false, animate = false)
        tog2.onChange = { on ->
            AppPrefs.setDockIos(this, on)
            scheduleApply(true)
        }
        row2.addView(tog2, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row2.setOnClickListener { tog2.toggle() }
        card.addView(row2, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(dividerView(this, pal, 70))

        // toggle bounce effect
        val row3 = LinearLayout(this)
        row3.orientation = LinearLayout.HORIZONTAL
        row3.gravity = Gravity.CENTER_VERTICAL
        row3.setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        row3.background = rippleOf(pal, null)
        val t3 = LinearLayout(this)
        t3.orientation = LinearLayout.VERTICAL
        t3.addView(tv(this, s("bounce_effect"), 16f, pal.text, true))
        row3.addView(t3, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(12), 0))
        val tog3 = ToggleView(this, pal)
        tog3.setChecked(AppPrefs.pillBounceOn(this), user = false, animate = false)
        tog3.onChange = { on ->
            AppPrefs.setPillBounceOn(this, on)
            scheduleApply(true)
        }
        row3.addView(tog3, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row3.setOnClickListener { tog3.toggle() }
        card.addView(row3, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun linkRow(kind: Int, title: String, desc: String, onClick: () -> Unit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(14), dp(14), dp(14))
        row.background = rippleOf(pal, null)
        row.isClickable = true
        row.isFocusable = true
        row.addView(badgeView(this, kind, 40), lpv(dp(40), dp(40)).m(0, 0, dp(14), 0))
        val t = LinearLayout(this)
        t.orientation = LinearLayout.VERTICAL
        t.addView(tv(this, title, 16f, pal.text, true))
        t.addView(tv(this, desc, 13f, pal.sub).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(2), 0, 0)
        })
        row.addView(t, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(IconView(this, IconView.CHEVRON, pal.sub), lpv(dp(20), dp(20)))
        row.setOnClickListener { onClick() }
        return row
    }

    private fun buildMoreCard(): View {
        val card = cardView(this, pal)
        card.addView(
            linkRow(IconView.BUG, s("bug_title"), s("bug_desc")) { showBugReport(this, pal, lang) },
            lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        card.addView(dividerView(this, pal, 70))
        card.addView(
            linkRow(IconView.INFO, s("about_title"), s("about_desc")) {
                startActivity(Intent(this, AboutActivity::class.java))
            },
            lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return card
    }

    private fun buildFooter(): View {
        val f = LinearLayout(this)
        f.orientation = LinearLayout.VERTICAL
        f.gravity = Gravity.CENTER_HORIZONTAL
        val link = tv(this, AppInfo.CHANNEL_NAME, 14f, pal.accent, true)
        link.gravity = Gravity.CENTER
        link.setPaddingRelative(dp(16), dp(10), dp(16), dp(10))
        link.background = rippleOf(pal, null)
        link.isClickable = true
        link.setOnClickListener { openUrl(this, lang, AppInfo.CHANNEL_URL) }
        f.addView(link, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val ver = tv(this, "IOSLock " + AppInfo.VERSION + "  \u2022  " + AppInfo.AUTHOR, 12f, pal.sub)
        ver.gravity = Gravity.CENTER
        f.addView(ver, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        f.layoutParams = lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(22), 0, 0)
        return f
    }
}
