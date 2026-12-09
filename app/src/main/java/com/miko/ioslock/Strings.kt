package com.miko.ioslock

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/** Informasi aplikasi (dipakai di halaman About dan laporan bug). */
object AppInfo {
    const val VERSION = "1.3"
    const val AUTHOR = "Miko Batagor"
    const val CHANNEL_NAME = "Batagor stuff"
    const val CHANNEL_URL = "https://t.me/jstzrvxstuff"
    const val DONATE_TEXT = "Buy me a coffee"
    const val DONATE_URL = "https://sociabuzz.com/mikobatagore/donate"
    const val REPORT_URL = "https://t.me/mkbtgr"
}

/** Pengaturan aplikasi. Nilai ini diterapkan ke System UI lewat property debug.ioslock.* (lihat RootUtil). */
object AppPrefs {
    const val PILL_DEFAULT = 0.845f
    const val PILL_MIN = 0.60f
    const val PILL_MAX = 1.0f
    const val PILL_SCALE_DEFAULT = 1.0f
    const val PILL_SCALE_MIN = 0.7f
    const val PILL_SCALE_MAX = 1.4f

    private fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("ioslock_app", Context.MODE_PRIVATE)

    fun powerBtn(c: Context): Boolean = sp(c).getBoolean("power_btn", false)
    fun setPowerBtn(c: Context, v: Boolean) { sp(c).edit().putBoolean("power_btn", v).apply() }

    fun pillFrac(c: Context): Float = sp(c).getFloat("pill_frac", PILL_DEFAULT).coerceIn(PILL_MIN, PILL_MAX)
    fun setPillFrac(c: Context, v: Float) { sp(c).edit().putFloat("pill_frac", v).apply() }

    fun pillScale(c: Context): Float = sp(c).getFloat("pill_scale", PILL_SCALE_DEFAULT).coerceIn(PILL_SCALE_MIN, PILL_SCALE_MAX)
    fun setPillScale(c: Context, v: Float) { sp(c).edit().putFloat("pill_scale", v).apply() }

    fun showNotifCenter(c: Context): Boolean = sp(c).getBoolean("show_notif_center", true)
    fun setShowNotifCenter(c: Context, v: Boolean) { sp(c).edit().putBoolean("show_notif_center", v).apply() }

    // preset gaya tumpukan notifikasi: 0 = Original, 1 = Stack 1 (bekas iOS stack style), 2 = Stack 2
    fun stackPreset(c: Context): Int {
        val s = sp(c)
        if (!s.contains("stack_preset")) {
            val old = s.getBoolean("dock_ios", false)
            s.edit().putInt("stack_preset", if (old) 1 else 0).apply()
        }
        return s.getInt("stack_preset", 0).coerceIn(0, 2)
    }
    fun setStackPreset(c: Context, v: Int) {
        val nv = v.coerceIn(0, 2)
        sp(c).edit().putInt("stack_preset", nv).putBoolean("dock_ios", nv != 0).apply()
    }
    fun dockIos(c: Context): Boolean = stackPreset(c) != 0
    fun setDockIos(c: Context, v: Boolean) {
        if (v) { if (stackPreset(c) == 0) setStackPreset(c, 1) }
        else setStackPreset(c, 0)
    }

    fun pillBounceOn(c: Context): Boolean = sp(c).getBoolean("pill_bounce_on", true)
    fun setPillBounceOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("pill_bounce_on", v).apply() }

    fun albumWallpaperBg(c: Context): Boolean = sp(c).getBoolean("album_wallpaper_bg", true)
    fun setAlbumWallpaperBg(c: Context, v: Boolean) { sp(c).edit().putBoolean("album_wallpaper_bg", v).apply() }

    // bagian-bagian efek pantulan notifikasi yang bisa dimatikan satu per satu
    fun bounceRubber(c: Context): Boolean = sp(c).getBoolean("bounce_rubber", true)
    fun setBounceRubber(c: Context, v: Boolean) { sp(c).edit().putBoolean("bounce_rubber", v).apply() }
    fun bounceSpring(c: Context): Boolean = sp(c).getBoolean("bounce_spring", true)
    fun setBounceSpring(c: Context, v: Boolean) { sp(c).edit().putBoolean("bounce_spring", v).apply() }
    fun bounceJelly(c: Context): Boolean = sp(c).getBoolean("bounce_jelly", true)
    fun setBounceJelly(c: Context, v: Boolean) { sp(c).edit().putBoolean("bounce_jelly", v).apply() }

    // pemberitahuan pembuka (muncul sekali) dan catatan pembaruan (muncul sekali per versi)
    fun noticeSeen(c: Context): Boolean = sp(c).getBoolean("notice_seen", false)
    fun setNoticeSeen(c: Context, v: Boolean) { sp(c).edit().putBoolean("notice_seen", v).apply() }
    fun whatsNewSeen(c: Context): String = sp(c).getString("whatsnew_seen", "") ?: ""
    fun setWhatsNewSeen(c: Context, v: String) { sp(c).edit().putString("whatsnew_seen", v).apply() }

    fun lang(c: Context): String = sp(c).getString("lang", null) ?: Strings.systemDefault()
    fun setLang(c: Context, v: String) { sp(c).edit().putString("lang", v).apply() }
}

/** Teks tiga bahasa: urutan array = [English, Indonesia, Arab]. */
object Strings {
    const val EN = "en"
    const val ID = "id"
    const val AR = "ar"

    fun systemDefault(): String = when (Locale.getDefault().language) {
        "in", "id" -> ID
        "ar" -> AR
        else -> EN
    }

    fun get(lang: String, key: String): String {
        val a = data[key] ?: return key
        val i = when (lang) {
            ID -> 1
            AR -> 2
            else -> 0
        }
        return a[i]
    }

    private val data: Map<String, Array<String>> = mapOf(
        "subtitle" to arrayOf(
            "iOS-style lock screen for TranOS",
            "Layar kunci gaya iOS untuk TranOS",
            "شاشة قفل بأسلوب iOS لنظام TranOS"
        ),
        "root_checking" to arrayOf(
            "Checking root access…",
            "Memeriksa akses root…",
            "جارٍ التحقق من صلاحية الروت…"
        ),
        "root_ok" to arrayOf(
            "Root access granted",
            "Akses root diberikan",
            "صلاحية الروت متاحة"
        ),
        "root_no" to arrayOf(
            "No root access, settings can't be applied",
            "Tidak ada akses root, pengaturan tidak bisa diterapkan",
            "لا توجد صلاحية روت، لن تُطبَّق الإعدادات"
        ),
        "sec_power" to arrayOf("Power menu", "Menu power", "قائمة الطاقة"),
        "powerbtn_title" to arrayOf(
            "Reset UI button",
            "Tombol Reset UI",
            "زر إعادة تشغيل الواجهة"
        ),
        "powerbtn_desc" to arrayOf(
            "Show a Reset UI button below Restart in the power menu.",
            "Tampilkan tombol Reset UI di bawah Restart pada menu power.",
            "إظهار زر «Reset UI» أسفل زر إعادة التشغيل في قائمة الطاقة."
        ),
        "sec_pill" to arrayOf("Notification pill", "Pil notifikasi", "كبسولة الإشعارات"),
        "pill_title" to arrayOf("Pill position", "Posisi pil", "موضع الكبسولة"),
        "pill_desc" to arrayOf(
            "Moves the notification count pill and the point where the notification dock comes out.",
            "Menggeser pil jumlah notifikasi sekaligus titik awal munculnya dock notifikasi.",
            "يحرّك كبسولة عدد الإشعارات ونقطة ظهور حزمة الإشعارات معها."
        ),
        "pill_position" to arrayOf("Position", "Posisi", "الموضع"),
        "pill_default" to arrayOf("Reset to default", "Kembalikan default", "استعادة الافتراضي"),
        "sec_effects" to arrayOf("Effects & options", "Efek & opsi", "التأثيرات والخيارات"),
        "pill_size" to arrayOf("Pill size", "Ukuran pil", "حجم الكبسولة"),
        "notif_center_text" to arrayOf("\"Notification Center\" text", "Teks \"Notification Center\"", "نص \"Notification Center\""),
        "dock_style" to arrayOf("Dock animation style", "Gaya animasi dock", "أسلوب حركة الحزمة"),
        "dock_style_ios" to arrayOf("Stacked iOS style", "Tumpuk gaya iOS", "تجميع بأسلوب iOS"),
        "bounce_effect" to arrayOf("Bounce effect", "Efek pantul", "تأثير الارتداد"),
        "sec_style" to arrayOf("Notification style", "Gaya notifikasi", "أسلوب الإشعارات"),
        "style_title" to arrayOf("Notification style", "Gaya notifikasi", "أسلوب الإشعارات"),
        "style_desc" to arrayOf(
            "How notifications are arranged when the dock opens.",
            "Bagaimana notifikasi ditata saat dock dibuka.",
            "كيف تُرتّب الإشعارات عند فتح الحزمة."
        ),
        "style_original" to arrayOf("Original", "Original", "الأصلي"),
        "style_original_desc" to arrayOf(
            "Cards in a simple list",
            "Kartu dalam daftar sederhana",
            "بطاقات في قائمة بسيطة"
        ),
        "style_ios" to arrayOf("Stack 1", "Stack 1", "Stack 1"),
        "style_ios_desc" to arrayOf(
            "Notifications stack from the first card to the last",
            "Notifikasi menumpuk dari kartu pertama sampai terakhir",
            "تتكدّس الإشعارات من البطاقة الأولى حتى الأخيرة"
        ),
        "style_stack2" to arrayOf("Stack 2", "Stack 2", "Stack 2"),
        "style_stack2_desc" to arrayOf(
            "Stack preset 2 (based on Stack 1)",
            "Preset tumpuk 2 (berbasis Stack 1)",
            "إعداد تجميع 2 (بناءً على Stack 1)"
        ),
        "bounce_effect_desc" to arrayOf(
            "Choose which bounce parts stay on.",
            "Pilih bagian pantulan yang tetap aktif.",
            "اختر أجزاء الارتداد التي تبقى مفعّلة."
        ),
        "disable_bounce" to arrayOf("Disable bounce", "Nonaktifkan pantulan", "تعطيل الارتداد"),
        "disable_bounce_desc" to arrayOf(
            "Turn off bounce effects. Tap to choose which ones.",
            "Matikan efek pantulan. Ketuk untuk memilih bagiannya.",
            "أوقف تأثيرات الارتداد. اضغط للاختيار."
        ),
        "bounce_editor_title" to arrayOf("Bounce effects", "Efek pantulan", "تأثيرات الارتداد"),
        "bounce_pill" to arrayOf("Pill bounce", "Pantulan pil", "ارتداد الكبسولة"),
        "bounce_rubber" to arrayOf("Edge rubber", "Karet di ujung daftar", "مطاطية الحد"),
        "bounce_spring" to arrayOf("Spring animation", "Animasi pegas", "حركة نابضية"),
        "bounce_jelly" to arrayOf("Jelly stretch", "Regangan jelly", "تمدد هلامي"),
        "hdr_reset" to arrayOf("Reset UI", "Reset UI", "إعادة الواجهة"),
        "hdr_settings" to arrayOf("Language", "Bahasa", "اللغة"),
        "sec_more" to arrayOf("More", "Lainnya", "المزيد"),
        "bug_title" to arrayOf("Bug report", "Laporkan bug", "الإبلاغ عن خطأ"),
        "bug_desc" to arrayOf(
            "Send a report to the developer via Telegram",
            "Kirim laporan ke pengembang lewat Telegram",
            "أرسل تقريرًا إلى المطوّر عبر تيليجرام"
        ),
        "about_title" to arrayOf("About", "Tentang", "حول التطبيق"),
        "about_desc" to arrayOf(
            "Version, author, support and links",
            "Versi, pembuat, dukungan dan tautan",
            "الإصدار والمطوّر والدعم والروابط"
        ),
        "settings" to arrayOf("Settings", "Pengaturan", "الإعدادات"),
        "language" to arrayOf("Language", "Bahasa", "اللغة"),
        "restart_cd" to arrayOf("Restart System UI", "Restart System UI", "إعادة تشغيل واجهة النظام"),
        "restart_title" to arrayOf("Restart System UI?", "Restart System UI?", "إعادة تشغيل واجهة النظام؟"),
        "restart_msg" to arrayOf(
            "The lock screen and status bar will reload for a moment.",
            "Layar kunci dan status bar akan dimuat ulang sebentar.",
            "ستُعاد تحميل شاشة القفل وشريط الحالة للحظات."
        ),
        "restart_yes" to arrayOf("Restart", "Restart", "إعادة التشغيل"),
        "cancel" to arrayOf("Cancel", "Batal", "إلغاء"),
        "restarting" to arrayOf(
            "Restarting System UI…",
            "Me-restart System UI…",
            "جارٍ إعادة تشغيل واجهة النظام…"
        ),
        "root_needed" to arrayOf(
            "Root access is needed for this",
            "Butuh akses root untuk ini",
            "هذه الميزة تحتاج إلى صلاحية الروت"
        ),
        "back" to arrayOf("Back", "Kembali", "رجوع"),
        "sec_media" to arrayOf("Media player", "Media player", "مشغل الوسائط"),
        "albumwallpaper_title" to arrayOf(
            "Album art wallpaper",
            "Wallpaper album art",
            "خلفية غلاف الألبوم"
        ),
        "albumwallpaper_desc" to arrayOf(
            "Use the playing album cover as a blurred ambient background on the lock screen.",
            "Gunakan cover album yang diputar sebagai latar belakang blur di layar kunci.",
            "استخدم غلاف الألبوم المُشغَّل كخلفية ضبابية في شاشة القفل."
        ),

        // laporan bug
        "bug_header" to arrayOf("Bug report", "Laporkan bug", "الإبلاغ عن خطأ"),
        "f_device" to arrayOf("Device", "Perangkat", "الجهاز"),
        "f_tranos" to arrayOf("TranOS version", "Versi TranOS", "إصدار TranOS"),
        "f_problem" to arrayOf("Problem", "Masalah", "المشكلة"),
        "hint_problem" to arrayOf(
            "Describe the problem and the steps to reproduce it",
            "Jelaskan masalahnya dan langkah untuk memunculkannya",
            "صف المشكلة وخطوات تكرارها"
        ),
        "bug_note" to arrayOf(
            "The report opens in Telegram. Review it, then press send there.",
            "Laporan akan dibuka di Telegram. Periksa lalu tekan kirim di sana.",
            "سيُفتح التقرير في تيليجرام. راجعه ثم اضغط إرسال هناك."
        ),
        "send" to arrayOf("Send", "Kirim", "إرسال"),
        "log_attach" to arrayOf(
            "Attach log file",
            "Lampirkan file log",
            "إرفاق ملف السجل"
        ),
        "log_attach_desc" to arrayOf(
            "Module log from System UI. Contains app package names only, no message content.",
            "Log modul dari System UI. Hanya berisi nama paket aplikasi, tanpa isi pesan.",
            "سجل الوحدة من واجهة النظام. يحتوي على أسماء الحزم فقط دون محتوى الرسائل."
        ),
        "bug_note_log" to arrayOf(
            "Telegram opens a share list. Choose @mkbtgr and press send; the log file is attached.",
            "Telegram akan membuka daftar bagikan. Pilih @mkbtgr lalu tekan kirim; file log ikut terlampir.",
            "سيفتح تيليجرام قائمة المشاركة. اختر @mkbtgr ثم اضغط إرسال؛ ملف السجل مرفق."
        ),
        "log_collecting" to arrayOf(
            "Collecting log…",
            "Mengumpulkan log…",
            "جارٍ جمع السجل…"
        ),
        "log_no_root" to arrayOf(
            "No root access, the report is sent without the module log",
            "Tidak ada akses root, laporan dikirim tanpa log modul",
            "لا توجد صلاحية روت، سيُرسل التقرير دون سجل الوحدة"
        ),
        "pick_chat" to arrayOf(
            "Choose @mkbtgr in Telegram",
            "Pilih @mkbtgr di Telegram",
            "اختر @mkbtgr في تيليجرام"
        ),
        "close" to arrayOf("Close", "Tutup", "إغلاق"),
        "notice_title" to arrayOf("Notice", "Pemberitahuan", "تنبيه"),
        "notice_free" to arrayOf(
            "This app is free. If you paid for this app, you've just been scammed.",
            "Aplikasi ini gratis. Jika anda membayar untuk aplikasi ini, berarti anda baru saja ditipu.",
            "هذا التطبيق مجاني. إذا دفعت مقابله فأنت تعرّضت للاحتيال للتو."
        ),
        "notice_contact" to arrayOf(
            "Contact here if you paid for this app, to report it:",
            "Hubungi di sini jika anda membayar untuk aplikasi ini, untuk melapor:",
            "تواصل هنا إذا دفعت مقابل هذا التطبيق للإبلاغ:"
        ),
        "wn_title" to arrayOf("What's new in", "Yang baru di", "الجديد في"),
        "wn_fixes" to arrayOf("Bug fixes", "Perbaikan bug", "إصلاح الأخطاء"),
        "wn_new" to arrayOf("New", "Tambahan", "الجديد"),
        "wn_fix1" to arrayOf(
            "The notification dock now grows out of the pill wherever the pill is placed: moved below the default position, the cards come back to the pill instead of the old default point.",
            "Dock notifikasi sekarang tumbuh dari pil di posisi mana pun pil diletakkan: saat pil digeser ke bawah dari default, kartu kembali ke pil, bukan ke titik default yang lama.",
            "تنمو حزمة الإشعارات الآن من الكبسولة أينما وُضعت: إذا نُقلت الكبسولة أسفل الموضع الافتراضي، تعود البطاقات إلى الكبسولة بدلًا من النقطة الافتراضية القديمة."
        ),
        "wn_fix2" to arrayOf(
            "Removed a stray triangle that could show up above the notification pill.",
            "Menghilangkan segitiga aneh yang bisa muncul di atas pil notifikasi.",
            "أُزيل مثلث غريب كان قد يظهر فوق كبسولة الإشعارات."
        ),
        "wn_new1" to arrayOf(
            "New stack animation styles for the dock: Stack 1 (peeking card deck) and Stack 2, selectable in Notification style.",
            "Gaya animasi tumpukan baru untuk dock: Stack 1 (dek kartu mengintip) dan Stack 2, bisa dipilih di Gaya notifikasi.",
            "أنماط حركة تجميع جديدة للحزمة: Stack 1 (رزمة بطاقات متراكبة) وStack 2، يمكن اختيارها من أسلوب الإشعارات."
        ),
        "wn_new2" to arrayOf(
            "The \"Notification Center\" title can now be turned off.",
            "Teks \"Notification Center\" sekarang bisa dihilangkan.",
            "يمكن الآن إخفاء نص \"Notification Center\"."
        ),
        "wn_new3" to arrayOf(
            "The pill position and size can now be set further, so the pill can be customized more freely.",
            "Posisi dan ukuran pil sekarang bisa diatur lebih jauh, jadi pil bisa disesuaikan lebih leluasa.",
            "أصبح من الممكن ضبط موضع الكبسولة وحجمها على نطاق أوسع، لتصحيحها بحرية أكبر."
        ),
        "problem_required" to arrayOf(
            "Please describe the problem first",
            "Isi masalahnya dulu",
            "يرجى وصف المشكلة أولًا"
        ),
        "copied" to arrayOf(
            "Report copied. Paste it in the chat if it doesn't appear.",
            "Laporan disalin. Tempel di chat jika belum muncul.",
            "تم نسخ التقرير. الصقه في المحادثة إن لم يظهر."
        ),
        "link_failed" to arrayOf(
            "Couldn't open the link",
            "Tidak bisa membuka tautan",
            "تعذّر فتح الرابط"
        ),

        // halaman about
        "version" to arrayOf("Version", "Versi", "الإصدار"),
        "author" to arrayOf("Author", "Pembuat", "المطوّر"),
        "channel" to arrayOf("Telegram channel", "Channel Telegram", "قناة تيليجرام"),
        "donate" to arrayOf("Donate", "Donasi", "التبرع"),
        "info_title" to arrayOf("Information", "Informasi", "المعلومات"),
        "support_title" to arrayOf("Support", "Dukungan", "الدعم"),
        "about_text" to arrayOf(
            "IOSLock brings an iOS-style notification experience to the lock screen of TranOS devices (Infinix, Tecno, itel). " +
                "Notifications gather in a neat stacked dock that opens with smooth swipe gestures, the clock keeps its depth effect, " +
                "and a glass pill shows the notification count together with a mini media player.",
            "IOSLock menghadirkan pengalaman notifikasi ala iOS di layar kunci perangkat TranOS (Infinix, Tecno, itel). " +
                "Notifikasi dikumpulkan dalam dock bertumpuk yang terbuka lewat gestur geser yang halus, jam tetap punya efek kedalaman, " +
                "dan pil kaca menampilkan jumlah notifikasi lengkap dengan mini media player.",
            "يقدّم IOSLock تجربة إشعارات بأسلوب iOS على شاشة قفل أجهزة TranOS (إنفينيكس وتكنو وإيتل). " +
                "تُجمَع الإشعارات في حزمة مرتّبة تُفتح بإيماءات سحب سلسة، وتحتفظ الساعة بتأثير العمق، " +
                "وتعرض كبسولة زجاجية عدد الإشعارات مع مشغّل وسائط مصغّر."
        ),
        "feat_title" to arrayOf("Highlights", "Fitur utama", "أبرز الميزات"),
        "feat1" to arrayOf(
            "Stacked notification dock with a smooth open animation",
            "Dock notifikasi bertumpuk dengan animasi buka yang halus",
            "حزمة إشعارات مرتّبة مع حركة فتح سلسة"
        ),
        "feat2" to arrayOf(
            "Scrollable list with a top fade and a side slider",
            "Daftar yang bisa digulir dengan fade atas dan slider samping",
            "قائمة قابلة للتمرير مع تلاشٍ علوي ومنزلق جانبي"
        ),
        "feat3" to arrayOf(
            "Glass pill with a mini media player",
            "Pil kaca dengan mini media player",
            "كبسولة زجاجية مع مشغّل وسائط مصغّر"
        ),
        "feat4" to arrayOf(
            "Adjustable pill position and an optional Reset UI button in the power menu",
            "Posisi pil bisa diatur dan tombol Reset UI opsional di menu power",
            "موضع كبسولة قابل للضبط وزر «Reset UI» اختياري في قائمة الطاقة"
        ),
        "req_title" to arrayOf("Requirements", "Persyaratan", "المتطلبات"),
        "req_text" to arrayOf(
            "Root access and LSPosed with the module enabled for System UI. After enabling it, restart System UI.",
            "Akses root dan LSPosed dengan modul aktif untuk System UI. Setelah diaktifkan, restart System UI.",
            "صلاحية الروت وLSPosed مع تفعيل الوحدة لواجهة النظام. بعد التفعيل أعد تشغيل واجهة النظام."
        )
    )
}
