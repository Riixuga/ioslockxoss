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
        body.addView(sectionLabel(this, pal, s("sec_style")))
        body.addView(buildStyleCard())
        body.addView(sectionLabel(this, pal, s("sec_media")))
        body.addView(buildMediaCard())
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

        // tombol Reset UI dan pengaturan: ikon dengan teks di bawahnya
        top.addView(
            labeledHeaderIcon(IconView.RESET, s("restart_cd"), s("hdr_reset")) { showRestartConfirm(this, pal, lang) },
            lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(dp(8), 0, 0, 0)
        )
        top.addView(
            labeledHeaderIcon(IconView.GEAR, s("settings"), s("hdr_settings")) {
                showLanguageSheet(this, pal, lang) { recreate() }
            },
            lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(dp(6), 0, 0, 0)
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
        top.addView(side, lpv(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        pad.addView(top, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val sl = GradientSlider(this, pal)
        slider = sl
        val range = AppPrefs.PILL_MAX - AppPrefs.PILL_MIN
        val startFrac = AppPrefs.pillFrac(this)
        sl.value = (startFrac - AppPrefs.PILL_MIN) / range
        pv.frac = startFrac
        pv.scale = AppPrefs.pillScale(this)
        pv.showLabel = AppPrefs.showNotifCenter(this)
        vt.text = fracText(startFrac)
        sl.onChange = { v, done ->
            val f = (Math.round((AppPrefs.PILL_MIN + v * range) * 200f) / 200f)
                .coerceIn(AppPrefs.PILL_MIN, AppPrefs.PILL_MAX)
            pv.frac = f
            vt.text = fracText(f)
            AppPrefs.setPillFrac(this, f)
            scheduleApply(done)
        }
        val posRow = LinearLayout(this)
        posRow.orientation = LinearLayout.HORIZONTAL
        posRow.gravity = Gravity.CENTER_VERTICAL
        posRow.addView(sl, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        posRow.addView(resetIconButton {
            val d = AppPrefs.PILL_DEFAULT
            sl.value = (d - AppPrefs.PILL_MIN) / range
            pv.frac = d
            vt.text = fracText(d)
            AppPrefs.setPillFrac(this, d)
            scheduleApply(true)
        }, lpv(dp(36), dp(36)).m(dp(6), 0, 0, 0))
        pad.addView(posRow, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(10), 0, 0))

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
        sizeRow.addView(resetIconButton {
            val d = AppPrefs.PILL_SCALE_DEFAULT
            ssl.value = (d - AppPrefs.PILL_SCALE_MIN) / sizeRange
            sizeText?.text = String.format(Locale.US, "%.2fx", d)
            AppPrefs.setPillScale(this, d)
            pv.scale = d
            scheduleApply(true)
        }, lpv(dp(36), dp(36)).m(dp(4), 0, 0, 0))
        pad.addView(sizeRow, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(6), 0, 0))
        ssl.onChange = { v, done ->
            val sc = (AppPrefs.PILL_SCALE_MIN + v * sizeRange).coerceIn(AppPrefs.PILL_SCALE_MIN, AppPrefs.PILL_SCALE_MAX)
            val r = (Math.round(sc * 100f) / 100f)
            sizeText?.text = String.format(Locale.US, "%.2fx", r)
            pv.scale = r
            AppPrefs.setPillScale(this, r)
            scheduleApply(done)
        }

        card.addView(pad, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // teks "Notification Center" dan efek pantulan dipindah ke tab pil ini
        card.addView(dividerView(this, pal, 16))
        card.addView(buildNotifCenterToggle(pv), lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(dividerView(this, pal, 16))
        card.addView(buildPillBounceToggle(), lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun labeledHeaderIcon(kind: Int, desc: String, label: String, onClick: () -> Unit): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(headerIconButton(this, kind, desc, onClick), lpv(dp(42), dp(42)))
        col.addView(tv(this, label, 10f, 0xE6FFFFFF.toInt(), true).apply { gravity = Gravity.CENTER }, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(3), 0, 0))
        return col
    }

    private fun resetIconButton(onClick: () -> Unit): FrameLayout {
        val f = FrameLayout(this)
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(pal.chip)
        f.background = rippleOf(pal, bg)
        f.isClickable = true
        f.isFocusable = true
        f.addView(IconView(this, IconView.RESET, pal.accent), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        f.setOnClickListener { onClick() }
        return f
    }

    private fun buildNotifCenterToggle(pv: PhonePreviewView): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        row.background = rippleOf(pal, null)
        row.addView(badgeView(this, IconView.TAG, 38), lpv(dp(38), dp(38)).m(0, 0, dp(12), 0))
        val t = LinearLayout(this)
        t.orientation = LinearLayout.VERTICAL
        t.addView(tv(this, s("notif_center_text"), 16f, pal.text, true))
        row.addView(t, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(12), 0))
        val tog = ToggleView(this, pal)
        tog.setChecked(AppPrefs.showNotifCenter(this), user = false, animate = false)
        tog.onChange = { on ->
            AppPrefs.setShowNotifCenter(this, on)
            pv.showLabel = on
            pv.invalidate()
            scheduleApply(true)
        }
        row.addView(tog, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setOnClickListener { tog.toggle() }
        return row
    }

    private fun buildPillBounceToggle(): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(14), dp(16), dp(14))
        row.background = rippleOf(pal, null)
        row.addView(badgeView(this, IconView.SLIDERS, 38), lpv(dp(38), dp(38)).m(0, 0, dp(12), 0))
        val t = LinearLayout(this)
        t.orientation = LinearLayout.VERTICAL
        t.addView(tv(this, s("bounce_effect"), 16f, pal.text, true))
        row.addView(t, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(12), 0))
        val tog = ToggleView(this, pal)
        tog.setChecked(AppPrefs.pillBounceOn(this), user = false, animate = false)
        tog.onChange = { on ->
            AppPrefs.setPillBounceOn(this, on)
            scheduleApply(true)
        }
        row.addView(tog, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setOnClickListener { tog.toggle() }
        return row
    }

    private fun buildStyleCard(): View {
        val card = cardView(this, pal)

        // ---- "Notification style": pilihan muncul ke bawah saat judulnya diketuk ----
        val checkOrig = IconView(this, IconView.CHECK, pal.accent)
        val checkS1 = IconView(this, IconView.CHECK, pal.accent)
        val checkS2 = IconView(this, IconView.CHECK, pal.accent)
        var preset = AppPrefs.stackPreset(this)
        fun refresh() {
            checkOrig.visibility = if (preset == 0) View.VISIBLE else View.INVISIBLE
            checkS1.visibility = if (preset == 1) View.VISIBLE else View.INVISIBLE
            checkS2.visibility = if (preset == 2) View.VISIBLE else View.INVISIBLE
        }
        fun pick(v: Int) {
            if (preset == v) return
            preset = v
            AppPrefs.setStackPreset(this, v)
            refresh()
            scheduleApply(true)
        }

        val options = LinearLayout(this)
        options.orientation = LinearLayout.VERTICAL
        options.setPaddingRelative(dp(12), 0, dp(12), dp(8))
        options.visibility = View.GONE
        options.addView(styleOption(IconView.PILL, s("style_original"), checkOrig) { pick(0) })
        options.addView(dividerView(this, pal, 46))
        options.addView(styleOption(IconView.STACK, s("style_ios"), checkS1) { pick(1) })
        options.addView(dividerView(this, pal, 46))
        options.addView(styleOption(IconView.STACK, s("style_stack2"), checkS2) { pick(2) })
        refresh()

        card.addView(
            expandableHeader(IconView.STACK, s("style_title"), s("style_desc"), options),
            lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        card.addView(options, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        card.addView(dividerView(this, pal, 16))

        // ---- "Bounce effect": tanpa tombol on/off, bagian pantulan muncul ke bawah ----
        val bounceOpts = LinearLayout(this)
        bounceOpts.orientation = LinearLayout.VERTICAL
        bounceOpts.setPaddingRelative(dp(12), 0, dp(12), dp(8))
        bounceOpts.visibility = View.GONE
        bounceOpts.addView(bouncePartRow(IconView.SLIDERS, s("bounce_rubber"), AppPrefs.bounceRubber(this)) {
            AppPrefs.setBounceRubber(this, it)
            scheduleApply(true)
        })
        bounceOpts.addView(dividerView(this, pal, 46))
        bounceOpts.addView(bouncePartRow(IconView.STACK, s("bounce_spring"), AppPrefs.bounceSpring(this)) {
            AppPrefs.setBounceSpring(this, it)
            scheduleApply(true)
        })
        bounceOpts.addView(dividerView(this, pal, 46))
        bounceOpts.addView(bouncePartRow(IconView.CHECK, s("bounce_jelly"), AppPrefs.bounceJelly(this)) {
            AppPrefs.setBounceJelly(this, it)
            scheduleApply(true)
        })

        card.addView(
            expandableHeader(IconView.SLIDERS, s("bounce_effect"), s("bounce_effect_desc"), bounceOpts),
            lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        card.addView(bounceOpts, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    /** Judul yang bisa diketuk: isi [target] muncul ke bawah, chevron berputar. */
    private fun expandableHeader(kind: Int, title: String, desc: String, target: View): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(16), dp(16), dp(12))
        row.background = rippleOf(pal, null)
        row.isClickable = true
        row.isFocusable = true
        row.addView(badgeView(this, kind, 38), lpv(dp(38), dp(38)).m(0, 0, dp(12), 0))
        val t = LinearLayout(this)
        t.orientation = LinearLayout.VERTICAL
        t.addView(tv(this, title, 16f, pal.text, true))
        t.addView(tv(this, desc, 13f, pal.sub).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(2), 0, 0)
        })
        row.addView(t, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(10), 0))
        val chev = IconView(this, IconView.CHEVRON, pal.sub)
        chev.rotation = 90f
        row.addView(chev, lpv(dp(20), dp(20)))
        row.setOnClickListener {
            val show = target.visibility != View.VISIBLE
            target.visibility = if (show) View.VISIBLE else View.GONE
            chev.animate().scaleY(if (show) -1f else 1f).setDuration(150L).start()
        }
        return row
    }

    /** Satu bagian efek pantulan dengan toggle sendiri (tanpa pantulan pil). */
    private fun bouncePartRow(kind: Int, title: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
        row.background = rippleOf(pal, null)
        row.isClickable = true
        row.isFocusable = true
        row.addView(badgeView(this, kind, 34), lpv(dp(34), dp(34)).m(0, 0, dp(12), 0))
        row.addView(tv(this, title, 15.5f, pal.text, true), lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(10), 0))
        val tog = ToggleView(this, pal)
        tog.setChecked(checked, user = false, animate = false)
        tog.onChange = { on -> onChange(on) }
        row.addView(tog, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setOnClickListener { tog.toggle() }
        return row
    }

    private fun styleOption(kind: Int, title: String, check: IconView, onClick: () -> Unit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
        row.background = rippleOf(pal, null)
        row.addView(badgeView(this, kind, 34), lpv(dp(34), dp(34)).m(0, 0, dp(12), 0))
        row.addView(tv(this, title, 15.5f, pal.text, true), lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(10), 0))
        row.addView(check, lpv(dp(22), dp(22)))
        row.setOnClickListener { onClick() }
        return row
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

    private fun buildMediaCard(): View {
        val card = cardView(this, pal)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
        row.background = rippleOf(pal, null)
        row.isClickable = true
        row.addView(badgeView(this, IconView.PILL, 44), lpv(dp(44), dp(44)).m(0, 0, dp(14), 0))
        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(tv(this, s("albumwallpaper_title"), 16f, pal.text, true))
        texts.addView(tv(this, s("albumwallpaper_desc"), 13f, pal.sub).apply {
            layoutParams = lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).m(0, dp(3), 0, 0)
        })
        row.addView(texts, lpv(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).m(0, 0, dp(12), 0))
        val toggle = ToggleView(this, pal)
        toggle.contentDescription = s("albumwallpaper_title")
        toggle.setChecked(AppPrefs.albumWallpaperBg(this), user = false, animate = false)
        toggle.onChange = { on ->
            AppPrefs.setAlbumWallpaperBg(this, on)
            scheduleApply(true)
        }
        row.addView(toggle, lpv(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setOnClickListener { toggle.toggle() }
        card.addView(row, lpv(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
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
