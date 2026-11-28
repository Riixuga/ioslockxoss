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
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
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
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.lang.ref.WeakReference
import java.util.Date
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
    // 1 = catat tiap frame (pre / cards / progress) ke logcat. Default mati supaya System UI tidak berat.
    val verbose: Boolean get() = prop("debug.ioslock.verbose") == "1"

    // kartu non-baris di stack (mis. kartu record layar / flashlight milik sistem) ikut ditata sebagai kartu
    // (matikan: setprop debug.ioslock.extracards 0). extraclass = potongan nama class yang dipaksa dianggap kartu,
    // dipisah koma (mis. setprop debug.ioslock.extraclass HighPriority,Ongoing)
    val extraCards: Boolean get() = prop("debug.ioslock.extracards") != "0"
    val extraClass: List<String> get() = prop("debug.ioslock.extraclass").split(',').map { it.trim() }.filter { it.isNotEmpty() }

    // mode stabil kartu (anti flick): cache tinggi kartu, kartu yang sedang di-swipe tidak ikut berubah tinggi
    // mendadak, dan kartu yang sempat hilang sebentar dari daftar tetap dipertahankan selama beberapa frame.
    // Matikan untuk membandingkan perilaku lama: setprop debug.ioslock.stable 0
    val stable: Boolean get() = prop("debug.ioslock.stable") != "0"

    // posisi bagian atas kartu teratas (0..1 tinggi layar): keadaan 2 (bawah jam tinggi) dan keadaan 3 (bawah jam biasa)
    val restFrac: Float get() = prop("debug.ioslock.restfrac").toFloatOrNull() ?: 0.575f
    val smallFrac: Float get() = prop("debug.ioslock.smallfrac").toFloatOrNull() ?: 0.345f
    // batas bawah daftar kartu keadaan 3 (di atas fingerprint dan teks bawah)
    val listBottomFrac: Float get() = prop("debug.ioslock.listbottom").toFloatOrNull() ?: 0.865f
    // keadaan 2: posisi tepi bawah tumpukan (0..1 tinggi layar) = garis merah. Default SAMA dengan batas bawah
    // keadaan 3 (listBottomFrac), jadi kartu paling bawah berhenti di garis yang sama di kedua keadaan.
    val bottom2Frac: Float get() = prop("debug.ioslock.bottom2").toFloatOrNull() ?: listBottomFrac
    // pita tidak boleh lebih tebal dari sekian kali tinggi kartu (supaya tetap menumpuk di belakang kartu depan, tanpa celah)
    val peekMaxFrac: Float get() = prop("debug.ioslock.peekmaxfrac").toFloatOrNull() ?: 0.9f
    // ketebalan minimal sebuah kartu yang menumpuk (dp)
    val minPeekDp: Float get() = prop("debug.ioslock.minpeekdp").toFloatOrNull() ?: 12f
    // meluncur tambahan saat kartu muncul; 0 = kartu keluar dari dasar tumpukan saja (lihat originFrac)
    val slideDp: Float get() = prop("debug.ioslock.slidedp").toFloatOrNull() ?: 0f
    // animasi buka tumpukan (keadaan 1 -> 2): semua kartu keluar dari satu titik di dasar tumpukan
    // (di atas teks "N Notifications"), kartu depan lebih dulu, kartu terakhir tetap di tempatnya.
    // Kalau pil nyala (pill 1), titik asal = pil itu sendiri (posisi dan ukurannya); originFrac dan openScale
    // di bawah hanya dipakai kalau pil dimatikan.
    // originFrac = tepi bawah titik asal itu (0..1 tinggi layar). openStagger = seberapa bergantian (0 = serentak, maks 0.8)
    // v0.51: bawaan openStagger diturunkan 0.42 -> 0.16 supaya kartu depan tidak jauh mendahului kartu lain
    // (sejak awal buka sudah terlihat seperti satu tumpukan).
    val originFrac: Float get() = prop("debug.ioslock.originfrac").toFloatOrNull() ?: 0.855f
    val openStagger: Float get() = prop("debug.ioslock.openstagger").toFloatOrNull() ?: 0.16f
    // skala awal kartu saat tumpukan dibuka (kecil, di garis asal), lalu membesar ke ukuran keadaan 2
    val openScale: Float get() = prop("debug.ioslock.openscale").toFloatOrNull() ?: 0.55f
    // v0.51: isi kartu ikut TUMBUH saat dibuka dari kapsul: isi diskala seragam (tanpa gepeng) sehingga selalu muat
    // di lebar kapsul yang sedang melebar, lalu membesar ke ukuran normal. Matikan (isi tetap penuh, hanya tertutup
    // mask): setprop debug.ioslock.opengrow 0. openContentMin = skala isi terkecil (0.2..1) saat masih di pil.
    val openGrow: Boolean get() = prop("debug.ioslock.opengrow") != "0"
    val openContentMin: Float get() = prop("debug.ioslock.opencontentmin").toFloatOrNull() ?: 0.3f
    // v0.51: selisih posisi kartu di belakang saat baru keluar dari pil (dp per kartu, maks 3 kartu), supaya sejak
    // awal sudah terlihat bertumpuk. Mengecil ke 0 selagi kartu bergerak ke posisinya. 0 = mati.
    // kecepatan buka kartu 1 relatif terhadap progres buka (1 = sama dengan kartu lain, 2 = dua kali lebih cepat).
    // v0.54: bawaan diturunkan 2 -> 1. Dulu 2 dipakai karena fade-in kartu terlambat; setelah fade-in terhubung dengan
    // pil (v0.53) kartu 1 jadi terlihat jauh mendahului kartu lain dan tumpukan tidak terlihat dari awal.
    // Naikkan sedikit kalau kartu 1 ingin sedikit lebih dulu. Atur: setprop debug.ioslock.firstspeed 1.2
    val firstSpeed: Float get() = prop("debug.ioslock.firstspeed").toFloatOrNull() ?: 1f
    val openDepthDp: Float get() = prop("debug.ioslock.opendepth").toFloatOrNull() ?: 6f
    // v0.52: kartu muncul bertahap (fade in) saat Notification Center baru dibuka: kartu 1 dan 2 memudar masuk sesuai
    // kemajuan buka masing-masing, sedangkan tumpukan di belakangnya (kartu 3 dst.) tetap transparan penuh sampai
    // kartu 1 dan 2 hampir terbuka penuh (openFadeFrom = kemajuan buka 0..1 saat tumpukan mulai memudar masuk,
    // makin dekat 1 makin lambat munculnya). Berlaku juga terbalik saat menutup. Matikan: setprop debug.ioslock.openfade 0
    val openFade: Boolean get() = prop("debug.ioslock.openfade") != "0"
    val openFadeFrom: Float get() = prop("debug.ioslock.openfadefrom").toFloatOrNull() ?: 0f
    // v0.53: kartu depan (full2 kartu pertama) memudar masuk TERHUBUNG dengan pil: rentang a-nya sama dengan pil
    // memudar keluar (pillFadeFrom..pillFadeTo), jadi saat pil menghilang kartu sudah tampil (crossfade, tanpa
    // celah kosong). Bisa digeser terpisah dari pil: setprop debug.ioslock.cardfadefrom 0.1 / cardfadeto 0.45
    // (makin kecil cardfadeto = kartu penuh lebih cepat). Berlaku untuk kartu 1 dan 2.
    val cardFadeFrom: Float get() = prop("debug.ioslock.cardfadefrom").toFloatOrNull() ?: pillFadeFrom
    val cardFadeTo: Float get() = prop("debug.ioslock.cardfadeto").toFloatOrNull() ?: pillFadeTo
    // v0.54: kartu 3 dst. memudar masuk LEBIH LAMBAT dari kartu 1 dan 2 dan bergantian: jendela fade-nya (selebar
    // jendela kartu 1-2) digeser ke belakang sebesar backFadeDelay (kartu 3) + backFadeStep per kartu berikutnya
    // (satuan a, 0..1), jadi tumpukan terlihat muncul satu per satu. 0 dan 0 = bersamaan dengan kartu 1-2.
    // Geseran dibatasi supaya semua kartu sudah penuh sebelum a = 0.9.
    // Atur: setprop debug.ioslock.backfadedelay 0.12 / debug.ioslock.backfadestep 0.06
    val backFadeDelay: Float get() = prop("debug.ioslock.backfadedelay").toFloatOrNull() ?: 0.08f
    val backFadeStep: Float get() = prop("debug.ioslock.backfadestep").toFloatOrNull() ?: 0.04f
    // v0.55: kartu media player (mode media saja) ikut fade-in terhubung dengan pil, sama seperti kartu 1 dan 2.
    // Matikan: setprop debug.ioslock.mediafade 0
    val mediaOpenFade: Boolean get() = prop("debug.ioslock.mediafade") != "0"
    // keadaan 2 -> 3: kartu ke-4 dan seterusnya tetap di posisi awal sampai kartu di depannya
    // mencapai lockAt (0..1 dari gerakan kartu itu). Makin kecil = makin cepat kartu berikutnya ikut bergerak.
    val lockAt: Float get() = prop("debug.ioslock.lockat").toFloatOrNull() ?: 0.5f
    // keadaan 2: jumlah kartu penuh (kartu depan), ini batas maksimum; kalau tidak muat sampai garis (mis. ada
    // media player) jumlahnya dikurangi otomatis. Kartu sisanya menumpuk di belakang kartu penuh terakhir seperti dock stage 3.
    val full2: Int get() = prop("debug.ioslock.full2").toIntOrNull() ?: 3
    // keadaan 2: jumlah pita tumpukan yang terlihat di bawah kartu penuh terakhir (dipakai kalau dockstack2 0)
    val bands2: Int get() = prop("debug.ioslock.bands2").toIntOrNull() ?: 2
    // keadaan 2: kalau jumlah kartu <= noStack2, tumpukan dihilangkan. 0 = selalu menumpuk
    val noStack2: Int get() = prop("debug.ioslock.nostack2").toIntOrNull() ?: 0
    val gap2Dp: Float get() = prop("debug.ioslock.gap2dp").toFloatOrNull() ?: 10f
    // keadaan 2: skala kartu depan pada mode dock (1 = normal). Hanya berlaku kalau ada kartu di belakangnya.
    val front2Scale: Float get() = prop("debug.ioslock.front2scale").toFloatOrNull() ?: 1f
    // keadaan 2: mode dock (kartu di belakang kartu penuh menumpuk seperti stage 3). Default nyala.
    // Matikan dengan: setprop debug.ioslock.dockstack2 0
    val dockStack2: Boolean get() = prop("debug.ioslock.dockstack2") != "0"
    // keadaan 2: kalau kartu penuh kurang muat, jarak antar kartu boleh negatif sampai sekian dp (kartu menumpuk
    // sedikit di belakang kartu di depannya). Kalau masih kurang, jumlah kartu penuh dikurangi: kartu di bawahnya
    // menumpuk sebagai S, sama seperti notifikasi lain (mis. kalau kartu depan adalah media player yang tinggi).
    val overlap2Dp: Float get() = prop("debug.ioslock.overlap2dp").toFloatOrNull() ?: 12f
    // keadaan 3: semua kartu tampil penuh dengan jarak kecil gap3Dp; bagian atas dipotong dengan fade.
    // Kartu yang tidak muat di bawah (batas listBottomFrac) tetap kecil dan menumpuk setebal dockDp,
    // lalu membesar saat daftar di-swipe naik. dockScale = pengecilan skala maksimum kartu di tumpukan bawah,
    // dockRefDp = seberapa jauh kartu di bawah batas sampai skalanya mencapai pengecilan maksimum.
    val gap3Dp: Float get() = prop("debug.ioslock.gap3dp").toFloatOrNull() ?: 8f
    val dockDp: Float get() = prop("debug.ioslock.dockdp").toFloatOrNull() ?: 30f
    val dockScale: Float get() = prop("debug.ioslock.dockscale").toFloatOrNull() ?: 0.12f
    val dockRefDp: Float get() = prop("debug.ioslock.dockrefdp").toFloatOrNull() ?: 240f
    // buka batas jumlah notifikasi yang ditampilkan sistem di lockscreen (matikan: setprop debug.ioslock.unlimit 0)
    val unlimit: Boolean get() = prop("debug.ioslock.unlimit") != "0"
    // slider scroll keadaan 3: lebar (dp), tampil/hilang (ms). Posisinya otomatis di tengah celah tepi layar dan kartu.
    val sliderDp: Float get() = prop("debug.ioslock.sliderdp").toFloatOrNull() ?: 4f
    val sliderHideMs: Long get() = prop("debug.ioslock.sliderhidems").toLongOrNull() ?: 900L
    val sliderFadeInMs: Long get() = prop("debug.ioslock.sliderfadein").toLongOrNull() ?: 150L
    val sliderFadeOutMs: Long get() = prop("debug.ioslock.sliderfadeout").toLongOrNull() ?: 350L
    // keadaan 3: kartu yang ter-scroll melewati garis atas (smallFrac) dipotong dengan fade setebal topFadeDp
    // (0 = potong datar). Wallpaper digelapkan sebesar dimAlpha (0..1) saat masuk keadaan 3 (0 = mati).
    val topFadeDp: Float get() = prop("debug.ioslock.topfade").toFloatOrNull() ?: 44f
    val dimAlpha: Float get() = prop("debug.ioslock.dim").toFloatOrNull() ?: 0.28f
    // dim wallpaper keadaan 3 (matikan: setprop debug.ioslock.dimon 0)
    val dimOn: Boolean get() = !Guard.noDim && prop("debug.ioslock.dimon") != "0"
    // blur notifikasi XOS (DepthUtil) untuk pil (matikan: setprop debug.ioslock.xosblur 0, pil pakai blur platform)
    val xosBlur: Boolean get() = !Guard.noXosBlur && prop("debug.ioslock.xosblur") != "0"
    // pengaman crash System UI (matikan: setprop debug.ioslock.noguard 1)
    val guardOff: Boolean get() = prop("debug.ioslock.noguard") == "1"
    // judul lagu di pil yang tidak muat: tahan di awal, geser dengan kecepatan sekian dp/detik, tahan di akhir
    val marqueeHoldMs: Long get() = prop("debug.ioslock.marqueehold").toLongOrNull() ?: 1500L
    val marqueeDpSec: Float get() = prop("debug.ioslock.marqueespeed").toFloatOrNull() ?: 34f
    // swipe naik keadaan 2 -> 3: kartu keluar dari tumpukan satu per satu (kartu depan lebih dulu).
    // 0 = semua kartu renggang bersamaan, makin besar makin bergantian (maksimum 0.8)
    val stagger: Float get() = prop("debug.ioslock.stagger").toFloatOrNull() ?: 0.36f
    // tiap pita tumpukan lebih tipis dari pita di depannya (1 = sama tebal),
    // dan pengecilan skala tiap pita (0.05 = 5% per pita)
    val bandDecay: Float get() = prop("debug.ioslock.banddecay").toFloatOrNull() ?: 0.85f
    val scaleStep: Float get() = prop("debug.ioslock.scalestep").toFloatOrNull() ?: 0.035f
    // posisi teks "N Notifications", dan apakah tetap tampil saat kartu muncul
    val countFrac: Float get() = prop("debug.ioslock.countfrac").toFloatOrNull() ?: 0.845f
    val countAlways: Boolean get() = prop("debug.ioslock.countalways") == "1"
    // teks "Notification Center": jarak dari tepi kiri (dp) dan ukuran (sp)
    val labelLeftDp: Float get() = prop("debug.ioslock.labelleftdp").toFloatOrNull() ?: 28f
    val labelSp: Float get() = prop("debug.ioslock.labelsp").toFloatOrNull() ?: 15f

    // pil kaca (blur) di belakang teks "N Notifications" (matikan: setprop debug.ioslock.pill 0).
    // Saat nyala, kartu keluar dari pil ini dan mengecil kembali ke pil: posisi tengah dan ukuran kartu
    // di awal animasi buka = posisi tengah dan ukuran pil.
    val pillOn: Boolean get() = prop("debug.ioslock.pill") != "0"
    // radius blur (px) dan tint putih (alpha 0..255) pil
    val pillBlurPx: Float get() = prop("debug.ioslock.pillblur").toFloatOrNull() ?: 60f
    val pillTintA: Int get() = prop("debug.ioslock.pilltint").toIntOrNull() ?: 56
    // jarak teks ke tepi pil: kiri-kanan dan atas-bawah (dp)
    val pillPadHDp: Float get() = prop("debug.ioslock.pillpadh").toFloatOrNull() ?: 16f
    val pillPadVDp: Float get() = prop("debug.ioslock.pillpadv").toFloatOrNull() ?: 7f
    // radius sudut pil (dp). Negatif = bulat penuh (setengah tinggi pil)
    val pillRadiusDp: Float get() = prop("debug.ioslock.pillradius").toFloatOrNull() ?: -1f
    // border kaca pil: lebar (dp) dan kekuatan kilau tepi (alpha 0..255)
    val pillBorderDp: Float get() = prop("debug.ioslock.pillborder").toFloatOrNull() ?: 1f
    val pillBorderA: Int get() = prop("debug.ioslock.pillbordera").toIntOrNull() ?: 110
    // lebar pil saat halaman mini media player aktif (dp)
    val pillMediaDp: Float get() = prop("debug.ioslock.pillmediaw").toFloatOrNull() ?: 208f
    // animasi pil saat masuk keadaan 2 (a = 0..1 kemajuan buka tumpukan): pil TIDAK berubah bentuk jadi kartu.
    // Pil hanya membesar sedikit dari ukuran aslinya (pillGrowScale: 0.14 = +14%) dan bergeser ke atas sedikit
    // (pillRiseDp), selesai di a = pillGrowEnd; lalu langsung memudar mulai a = pillFadeFrom sampai hilang
    // di a = pillFadeTo. Isi pil (teks jumlah / mini media) ikut memudar bersama pil dan berada di belakang kartu.
    val pillGrowEnd: Float get() = prop("debug.ioslock.pillgrowend").toFloatOrNull() ?: 0.4f
    val pillFadeFrom: Float get() = prop("debug.ioslock.pillfadefrom").toFloatOrNull() ?: 0.1f
    val pillFadeTo: Float get() = prop("debug.ioslock.pillfadeto").toFloatOrNull() ?: 0.45f
    val pillGrowScale: Float get() = prop("debug.ioslock.pillgrowscale").toFloatOrNull() ?: 0.14f
    val pillRiseDp: Float get() = prop("debug.ioslock.pillrise").toFloatOrNull() ?: 14f
    // v0.56: pil memantul dan "cair" saat KEMBALI muncul ketika keluar dari mode notifikasi / media player (menutup):
    // lebar dan tinggi pil bergantian menyempit-melebar dengan arah berlawanan (squash and stretch, tinggi sedikit
    // tertinggal) lalu menetap. Mulai saat kemajuan buka a turun ke pillBounceAt.
    // pillBounce = besar goyang (0 = mati, 0.13 = sampai 13% lebar), pillBounceHz = kecepatan goyang,
    // pillBounceDamp = peredaman (makin besar makin cepat diam). Atur: setprop debug.ioslock.pillbounce 0.2
    val pillBounce: Float get() = prop("debug.ioslock.pillbounce").toFloatOrNull() ?: 0.13f
    val pillBounceHz: Float get() = prop("debug.ioslock.pillbouncehz").toFloatOrNull() ?: 2.6f
    val pillBounceDamp: Float get() = prop("debug.ioslock.pillbouncedamp").toFloatOrNull() ?: 4.5f
    val pillBounceAt: Float get() = prop("debug.ioslock.pillbounceat").toFloatOrNull() ?: 0.3f
    // v0.56: keadaan 3 dengan notifikasi sedikit (daftar tidak bisa digulir): didorong naik lebih jauh, tumpukan kartu
    // "pepat" cair seperti menabrak teks Notification Center. Tepi atas tumpukan TETAP di batas yang sama; kartu
    // memendek ke arah atas, sedikit melebar, lalu memantul kembali (sempat melar) saat dilepas.
    // overMaxDp = jarak dorong jari yang dihitung penuh (karet), overSquish = pepat maksimum (0.15 = tumpukan
    // memendek 15%), overWide = pelebaran kartu relatif terhadap pepat, overHz / overDamp = pantulan saat dilepas.
    // Matikan: setprop debug.ioslock.overbounce 0
    val overBounce: Boolean get() = prop("debug.ioslock.overbounce") != "0"
    val overMaxDp: Float get() = prop("debug.ioslock.overmax").toFloatOrNull() ?: 64f
    val overSquish: Float get() = prop("debug.ioslock.oversquish").toFloatOrNull() ?: 0.15f
    val overWide: Float get() = prop("debug.ioslock.overwide").toFloatOrNull() ?: 0.25f
    val overHz: Float get() = prop("debug.ioslock.overhz").toFloatOrNull() ?: 1.9f
    val overDamp: Float get() = prop("debug.ioslock.overdamp").toFloatOrNull() ?: 4.2f
    // geser kanan/kiri pil (halaman jumlah <-> mini media) juga berlaku kalau dimulai di ATAS pil: zona geser
    // dimulai dari pillZoneTopFrac (0..1 tinggi layar dari atas) sampai tepi bawah pil. Ketukan tetap hanya di pil.
    val pillZoneTopFrac: Float get() = prop("debug.ioslock.pillzonetop").toFloatOrNull() ?: 0.15f
    // media player dipisah dari notification center (matikan: setprop debug.ioslock.splitmedia 0).
    // Nyala: kartu media tidak ikut di tumpukan / hitungan "N Notifications"; saat pil di halaman media (B),
    // swipe naik atau ketuk pil hanya membuka dock media player (tanpa teks "Notification Center").
    val splitMedia: Boolean get() = prop("debug.ioslock.splitmedia") != "0"
    // keadaan 2B (hanya media player): tepi bawah kartu media tepat di garis bawah keadaan 2 (bottom2Frac),
    // sama seperti tumpukan notifikasi di A. Nilai ini offset tambahan (dp, positif = lebih ke bawah), default 0
    val soloDownDp: Float get() = prop("debug.ioslock.solodown").toFloatOrNull() ?: 0f
    // faktor fling daftar keadaan 3 (0 = tanpa fling)
    val flingFactor: Float get() = prop("debug.ioslock.fling").toFloatOrNull() ?: 0.22f
    // 1 = catat background tiap bagian kartu notifikasi (untuk mencari tahu blur apa yang dipakai kartu)
    val cardBgDump: Boolean get() = prop("debug.ioslock.cardbgdump") != "0"

    // jarak swipe tiap tahap (dp)
    val rangeDp: Float get() = prop("debug.ioslock.rangedp").toFloatOrNull() ?: 150f
    // responsif: kecepatan swipe (dp/detik) yang dianggap "lempar" -> langsung ke keadaan berikutnya;
    // openAt = jarak minimal (0..1 dari tahap) untuk membuka dari keadaan 1 tanpa lempar
    val flingOpenDpS: Float get() = prop("debug.ioslock.flingopen").toFloatOrNull() ?: 450f
    val openAt: Float get() = prop("debug.ioslock.openat").toFloatOrNull() ?: 0.2f
    // bentuk dock saat dibuka: kartu berawal sebesar dan sebulat pil lalu melebar tanpa terdistorsi, sudut kembali ke
    // bentuk semula (matikan: setprop debug.ioslock.morph 0). cardRadiusDp = cadangan radius sudut kartu normal
    val morph: Boolean get() = prop("debug.ioslock.morph") != "0"
    val cardRadiusDp: Float get() = prop("debug.ioslock.cardradiusdp").toFloatOrNull() ?: 22f
    val stage2Dp: Float get() = prop("debug.ioslock.stage2dp").toFloatOrNull() ?: 100f
    val bottomZoneDp: Float get() = prop("debug.ioslock.bottomdp").toFloatOrNull() ?: 120f

    // tombol "Reset UI" di menu power. Default MATI; dinyalakan dari aplikasi IOSLock
    // (atau manual: setprop debug.ioslock.powerbtn 1)
    val powerBtn: Boolean get() = !Guard.safe && prop("debug.ioslock.powerbtn") == "1"
    // 1 = catat semua teks di tiap window baru (untuk mencari tahu menu power ada di mana)
    val pwrDump: Boolean get() = prop("debug.ioslock.pwrdump") == "1"
    // kalau jalur root tidak mematikan System UI dalam sekian ms, System UI mematikan dirinya sendiri (0 = tanpa cadangan)
    val restartFallbackMs: Long get() = prop("debug.ioslock.restartfallback").toLongOrNull() ?: 2000L
}

/**
 * Pengaman crash System UI.
 * - Mencatat setiap crash System UI (stack trace) ke files/ioslock_crash.txt (ikut terbaca di laporan bug lewat root).
 * - Crash yang mencurigakan (jejaknya menyebut modul, atau terjadi <20 detik setelah modul menata lockscreen)
 *   dihitung. Setelah 1 crash: efek berisiko (dim dan blur XOS pil) dimatikan 24 jam. Setelah 2 crash dalam
 *   15 menit: seluruh modul diam 15 menit, supaya crash loop terputus.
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

class MainHook : IXposedHookLoadPackage {

    companion object {
        const val GEAR_KEY = "key_switch_gear_to_small"
        const val MODULE_PKG = "com.miko.ioslock"
        const val RESTART_ACTION = "com.miko.ioslock.RESTART_SYSTEMUI"
        const val RESET_UI_LABEL = "Reset UI"
    }

    private val tag = "[IOSLock]"
    private val lastLog = ConcurrentHashMap<String, Long>()
    private val lastMsg = ConcurrentHashMap<String, String>()
    private val dumped = ConcurrentHashMap.newKeySet<String>()

    // kata kunci notifikasi yang BUKAN media player (record layar, screenshot, dll.)
    private val recordHints = listOf("record", "screenrec", "capture")

    // lazy: objek MainHook dibuat LSPosed saat proses di-fork dari zygote, ketika main looper belum ada.
    // Handler(Looper.getMainLooper()) langsung di field = NullPointerException dan class gagal dimuat.
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile private var stackRef: WeakReference<View>? = null

    // 0 = SHADE, 1 = KEYGUARD, 2 = SHADE_LOCKED, -1 = belum diketahui
    @Volatile private var barState = -1

    // posisi asli tiap kartu: [dasarY, tulisY, dasarZ, tulisZ, tulisX]
    private val rowState = WeakHashMap<View, FloatArray>()

    // mode stabil: tinggi terakhir yang valid per kartu, dan waktu terakhir kartu itu terlihat di daftar
    private val hCache = WeakHashMap<View, Float>()
    private val seenAt = WeakHashMap<View, Long>()
    private var lastCardN = -1

    // daftar kartu terakhir yang sudah dikonfirmasi (urut dari atas). Dipakai selama jumlah kartu berubah sesaat,
    // supaya frame itu tetap ditata (tidak return) dan tidak jatuh ke tata letak bawaan sistem.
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

    // tinggi kandidat baru per kartu: [tinggi, waktu pertama kali terlihat]. Dipakai visH supaya lonjakan
    // tinggi 1-beberapa frame tidak dipakai (nilai baru hanya dipakai kalau bertahan)
    private class HCand(var v: Float, var t: Long)
    private val hCand = WeakHashMap<View, HCand>()

    // dock sedang terlihat (a > 0.02). Selama terlihat, tinggi kartu dikunci: SystemUI kadang mengukur ulang
    // baris dengan tinggi ~setengah / ~ganda, dan itu tidak boleh menggeser tata letak yang sudah tampil.
    @Volatile private var stackOpen = false
    // dock benar-benar terbuka (a >= 0.98).
    @Volatile private var stackLocked = false
    // urutan kartu yang dipakai selama dock terlihat (posisi baris dari SystemUI sering bergeser)
    private val slotOf = WeakHashMap<View, Int>()
    // jumlah kartu yang menunggu konfirmasi (perubahan 1-2 frame diabaikan)
    private var pendCardN = -1
    private var pendCardNAt = 0L

    // pengaturan clip asli view induk stack: [clipChildren, clipToPadding]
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

    // label
    private var labelCenter: TextView? = null
    private var labelCount: TextView? = null

    // pil kaca di belakang teks "N Notifications"
    private var pill: PillView? = null
    private var pillBlur: Drawable? = null
    private var pillBlurTries = 0
    private var pillCreatedAt = 0L
    private var pillLastBlur = -1
    private var pillLastTint = -1
    private var pillLastRad = -1f
    // blur notifikasi XOS (render effect cross-window yang sama dengan latar kartu notifikasi)
    private var tranView: Any? = null
    private var pillXosBlur: WeakReference<View>? = null
    private var pillXosTries = 0
    // geometri pil terakhir dalam piksel layar: [left, top, lebar, tinggi]
    private var pillGeo = FloatArray(4)
    // jumlah notifikasi terakhir (tanpa kartu media kalau splitMedia nyala)
    private var lastCount = 0

    // AOD (always-on display)
    @Volatile private var aod = false

    // halaman mini media player di pil (0 = jumlah notifikasi, 1 = media)
    @Volatile private var pillMediaT = 0f
    private var pillMediaAnim: ValueAnimator? = null
    private var pillMediaTarget = 0f
    private var pillTouch = false
    private var pillTaken = false
    // sentuhan dimulai tepat di dalam pil (bukan hanya di zona geser di atasnya): hanya ini yang boleh jadi ketukan
    private var pillInRect = false
    private var pillStartX = 0f
    private var pillStartT = 0f
    private var pillDownAt = 0L
    private var pillMoved = false
    private var mediaRowRef: WeakReference<View>? = null
    // kartu media yang disembunyikan dari notification center (dipulihkan di reset)
    private var hiddenMediaRef: WeakReference<View>? = null
    private var mediaScanAt = 0L
    private var mediaAvailable = false
    private var mediaTitle = ""
    private var mediaText = ""
    private var mediaArtBmp: Bitmap? = null
    private var mediaArtKey = ""
    private var mediaArtFailAt = 0L
    private var dimBroken = false

    // saat mini media ditekan / di-swipe naik: hanya kartu media yang dibuka
    private var soloMedia = false
    // state B: geser horizontal di kartu media ditelan (media player tidak bisa dihapus)
    private var soloBlock = false
    private var soloDownX = 0f
    private var soloDownY = 0f
    private var soloCardRef: WeakReference<View>? = null
    @Volatile private var soloOpenT = 0f
    private var soloAnim: ValueAnimator? = null
    // kartu media hilang sesaat (bind ulang): mode media baru ditutup kalau hilangnya > 450 ms
    private var soloMissAt = 0L

    // fling scroll keadaan 3
    private var scrollAnimator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null

    // state gestur. progress: 0..1 = kartu muncul (keadaan 1 -> 2), 1..2 = naik (keadaan 2 -> 3)
    // Selama animasi pegas, progress boleh sedikit melewati target (pantulan), maksimum ~2.08
    @Volatile private var progress = 0f
    private var downX = 0f
    private var downY = 0f
    private var startY = 0f
    private var baseProgress = 0f
    private var tracking = false
    private var taken = false
    private var applied = false
    private var animator: ValueAnimator? = null
    // target animasi snap terakhir: kalau animasi terputus sentuhan, gestur yang berakhir tanpa swipe melanjutkannya
    private var lastSnapTarget = -1f

    // pengaman gestur menggantung (UP / CANCEL hilang): lepas dan tempel ke keadaan terdekat
    private var lastTouchAt = 0L
    private val touchWatch = Runnable { watchdog() }

    // v0.56: dorongan melewati keadaan 3 saat daftar tidak bisa digulir (px, + = didorong naik; boleh negatif sesaat
    // saat memantul kembali = melar) dan animasi pantulannya
    @Volatile private var overPx = 0f
    private var overAnim: ValueAnimator? = null
    // v0.56: animasi menutup sedang berjalan dan pil belum diberi goyang cair (dipicu di updatePill)
    private var pillWobPending = false

    // efek jelly: kecepatan animasi (satuan progress per detik) hanya selama animasi lepas-jari
    @Volatile private var jellyV = 0f
    private var jellyLastP = 0f
    private var jellyLastT = 0L

    // kartu non-baris (record layar / flashlight milik sistem): hasil deteksi disimpan 250 ms [waktu, 0/1]
    private val extraCache = WeakHashMap<View, LongArray>()

    // fade in kartu saat dock dibuka: [alpha asli dari sistem, alpha terakhir yang kita pasang, 1 = kita yang menyembunyikan (INVISIBLE)]
    private val fadeState = WeakHashMap<View, FloatArray>()

    // scroll daftar di keadaan 3 (px) dan slider di tepi kanan
    @Volatile private var scrollY = 0f
    @Volatile private var scrollMaxPx = 0f
    private var baseScroll = 0f
    private var slider: SliderView? = null
    private var sliderShown = false
    private var sliderDrag = false
    private var sliderTrackTop = 0f
    private var sliderTrackH = 0f
    private var sliderThumbH = 0f
    private var sliderOn = false
    @Volatile private var sliderPoke = false
    private var lastScrollSeen = 0f
    private val sliderHideRunnable = Runnable { fadeSlider(false) }

    // fade atas daftar (mask lewat hook dispatchDraw milik view stack)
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

    // dim wallpaper di keadaan 3
    private var dimView: View? = null

    // batas jumlah notifikasi: field int di stack yang ikut diangkat (jaring pengaman selain hook setter)
    private var limitFieldsCls: Class<*>? = null
    private var limitFields: List<java.lang.reflect.Field> = emptyList()
    private var lastChildDump = 0L

    // tombol Reset UI di menu power
    private val pwrTag = "ioslock_reset_ui"
    private var powerWordsCache: Pair<Set<String>, Set<String>>? = null

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "com.android.systemui") return
        val cl = lpparam.classLoader
        log("v0.56 loaded into SystemUI")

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
            tracking = false
            taken = false
            progress = 0f
            scrollY = 0f
            bouncerHook = false
            lastGearWritten = null
            applyState()
        })

        // AOD: saat always-on display aktif, pil dan label harus memudar keluar.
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

        hook(cl, panel, "positionClockAndNotifications", after = { applyState() })

        // Pengaman crash System UI (lihat object Guard): dipasang sedini mungkin
        hook(cl, "android.app.Application", "onCreate", after = { p ->
            val app = p.thisObject as? Context
            if (app != null && app.packageName == "com.android.systemui") Guard.init(app)
        })

        // Listener pre-draw kita harus jalan PALING AKHIR. Tiap ada listener baru di ViewTreeObserver stack
        // (mis. mChildrenUpdater milik sistem saat count notifikasi berubah), daftarkan ulang listener kita
        // supaya urutannya di belakang. Kalau tidak, sistem mereset tata letak kita setelah kita selesai = kedip 1 frame.
        hook(cl, "android.view.ViewTreeObserver", "addOnPreDrawListener", after = { p ->
            val l = p.args.getOrNull(0) ?: return@hook
            if (l === drawListener) return@hook
            val vto = p.thisObject as? ViewTreeObserver ?: return@hook
            if (drawVto?.get() !== vto || !vto.isAlive) return@hook
            vto.removeOnPreDrawListener(drawListener)
            vto.addOnPreDrawListener(drawListener)
            once("lastOrder") { log("listener pre-draw dipindah ke urutan terakhir") }
        })
        // cadangan kalau urutan di atas tidak cukup: tata ulang tepat setelah sistem selesai menerapkan state baris
        for (c in listOf(
            "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
            "com.android.systemui.statusbar.notification.stack.TrNotificationStackScrollLayout"
        )) {
            hook(cl, c, "updateChildren", after = { if (applied && !screenOff) applyState() })
        }

        // Buka batas jumlah notifikasi yang ditampilkan sistem di lockscreen
        // (kalau tidak, kartu di luar batas disembunyikan sistem dan tidak ikut ditata)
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

        // State status bar: hanya ambil alih saat KEYGUARD (bukan shade / QS di lockscreen)
        hook(cl, stateCtl, "setState", after = { p ->
            val s = p.args.getOrNull(0) as? Int ?: return@hook
            if (s == 1 && barState != 1) {
                animator?.cancel()
                // progress direset, jadi mode media (2B) juga harus ikut dibersihkan; kalau tidak, mode media
                // tertinggal tanpa progress dan menelan geser horizontal pil
                soloAnim?.cancel()
                clearSolo()
                progress = 0f
                scrollY = 0f
                bouncerHook = false
                lastGearWritten = null
            }
            barState = s
            if (s != 1) clearMask(stackRef?.get())   // keluar dari keyguard = fade dimatikan
            logT("barState", "state=$s", discrete = true)
            applyState()
        })

        // Ambil View stack notifikasi dari controller-nya (field mView)
        hook(cl, stack, "updateVisibility", after = { p ->
            val v = try {
                XposedHelpers.getObjectField(p.thisObject, "mView") as? View
            } catch (t: Throwable) { null }
            if (v != null) stackRef = WeakReference(v)
        })

        // Tangkap sentuhan di window shade
        hook(cl, shadeWindow, "dispatchTouchEvent", before = { p -> handleTouch(p) })

        // Menu power: setiap window baru di System UI dipindai; kalau isinya "Power Off" + "Restart"
        // maka tombol "Reset UI" ditambahkan di bawahnya (lihat bagian tombol Reset UI)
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
                                tracking = false
                                taken = false
                                progress = 0f
                                scrollY = 0f
                                bouncerHook = false
                                lastGearWritten = null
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

    // AOD masuk/keluar: reset gestur dan sembunyikan pil dengan fade.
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
        if (on) {
            progress = 0f
            scrollY = 0f
            soloMedia = false
            soloCardRef = null
            soloOpenT = 0f
            hideDim()
            hideLabels(fadePill = true)
        } else {
            applyState()
        }
    }

    // ---- setting gear ----

    private fun shouldForceGear(): Boolean = Config.gesture && Config.gearForce && barState == 1

    private fun shouldUnlimit(): Boolean = Config.gesture && Config.unlimit && onKeyguardState()

    // "1" = jam biasa (kecil), "0" = jam tinggi
    private fun desiredGear(): String = if (qOf(progress) >= Config.gearAt) "1" else "0"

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
        // hanya ada media player (kartunya bukan baris notifikasi): pil media tetap boleh disentuh
        return Config.splitMedia && mediaAvailable
    }

    // Apakah kedua halaman pil (jumlah <-> media) tersedia SEKARANG. Dihitung langsung dari stack, tidak hanya dari
    // lastCount / mediaAvailable yang bisa basi sesaat setelah mode media (2B) ditutup, supaya geser pil tidak
    // ditolak gara-gara nilai lama.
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

    // kartu sungguhan di stack: baris notifikasi, ATAU kartu non-baris milik sistem (record layar, flashlight, dll.)
    // yang terlihat berisi teks (lihat isExtraCard). Dulu semua anak stack yang bukan footer/header lolos, jadi
    // TrNotificationShelf, HighPriorityNotificationContainer dan MediaContainerView ikut dihitung sebagai kartu
    // begitu dock terbuka (angka "N Notifications" naik sendiri, mis. 2 -> 3, lalu kembali). Sekarang yang lolos hanya
    // baris, atau kartu non-baris yang benar-benar punya ukuran dan teks (shelf, kontainer kosong, media tidak lolos).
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

    // Kartu non-baris di stack: kartu record layar / flashlight milik sistem bukan ExpandableNotificationRow, jadi
    // dulu tidak ikut ditata dan tampil diam di belakang. Dianggap kartu kalau: ViewGroup selebar >= 160dp,
    // setinggi >= 36dp, dan punya TextView yang terlihat. Nama class bisa dipaksa lewat debug.ioslock.extraclass.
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

    // view yang masih hidup di layout (tidak GONE, punya ukuran). Dipakai juga untuk pencarian media.
    private fun alive(c: View): Boolean = c.visibility != View.GONE && c.width > 0 && c.height > 0

    // tinggi kartu mentah. Baris notifikasi punya tinggi view (getHeight) yang bisa jauh lebih besar dari
    // tinggi yang digambar (getActualHeight), terutama notifikasi pesan/GIF.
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

    // Tinggi kartu yang dipakai untuk tata letak. Nilai baru dari SystemUI hanya dipakai kalau BERTAHAN >= 250 ms.
    // Lonjakan 1-beberapa frame (mis. 132 -> 237 saat baris dibind ulang, atau tinggi terkompres ~setengah) diabaikan,
    // jadi dock tidak memanjang / bergeser lalu normal lagi (flick).
    private fun visH(c: View): Float {
        val raw = rawH(c)
        if (!Config.stable) return raw
        // kartu media tidak ikut debounce: tingginya berubah saat dibuka dan tidak ada flicker jumlah di sini.
        // Debounce 250 ms membuatnya tampil pendek/gepeng lalu melompat ke tinggi penuh.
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

    // kartu baru saja terlihat di daftar (dalam 250 ms terakhir): tetap dihitung walau sempat hilang sebentar
    private fun recentlySeen(c: View): Boolean {
        if (!Config.stable) return false
        val t = seenAt[c] ?: return false
        return SystemClock.uptimeMillis() - t < 250L
    }

    // kartu nyata: bukan view hantu (tidak terlihat atau terlalu pendek).
    // Kartu yang sedang di-swipe atau baru saja terlihat tidak dibuang walau alpha-nya sedang berubah.
    private fun isReal(c: View): Boolean {
        if (!isCard(c)) return false
        val dp = c.resources.displayMetrics.density
        val cn = c.javaClass.name
        val rowLike = cn.contains("ExpandableNotif") || cn.contains("NotificationRow")
        val grace = recentlySeen(c)
        val swiped = abs(c.translationX) > 0.5f
        // kartu yang sudah pernah ditata selama dock terlihat tetap dihitung, walau SystemUI sempat membuatnya
        // 0 piksel / alpha 0 saat mengukur ulang. Dulu ini yang membuat jumlah kartu jatuh 7 -> 1 lalu balik 7.
        val managed = stackOpen && (hCache.containsKey(c) || rowState.containsKey(c))
        // tinggi yang dipakai untuk ambang ini adalah tinggi layout (c.height), BUKAN getActualHeight:
        // SystemUI menekan tinggi aktual baris sampai ~setengah (mis. 1078/127) saat mengukur ulang, dan
        // ambang lama (56dp) membuat semua kartu gugur serentak (n=8 -> n=0 -> n=8 = flick).
        // Kartu non-baris (record / flashlight) lebih pendek dari baris notifikasi, ambangnya 36dp.
        if (c.height < (if (rowLike) 56f else 36f) * dp && !grace && !managed) return false
        return sysAlpha(c) > 0.05f || swiped || grace || managed
    }

    // kartu yang ikut dihitung dan ikut ditata. INVISIBLE sengaja ikut: kartu di luar batas jumlah
    // notifikasi lockscreen disembunyikan sistem dengan INVISIBLE (bukan GONE), dan harus dimunculkan lagi
    // di applyStack. Hanya GONE yang berarti kartu itu benar-benar dibuang sistem.
    private fun isLaidOut(c: View): Boolean {
        val managed = stackOpen && (hCache.containsKey(c) || rowState.containsKey(c))
        // kartu yang dikelola tidak dibuang hanya karena ukurannya sempat 0 selama dock terlihat; hanya GONE
        // (benar-benar dibuang sistem) yang mengeluarkannya
        val ok = if (managed) c.visibility != View.GONE else alive(c)
        return ok && isReal(c)
    }

    // jumlah notifikasi: grup dihitung per anak (baris grup = jumlah anaknya), SETIAP kartu lain = 1.
    // v0.51: kartu non-baris milik sistem (record layar, flashlight, dll.) selalu dihitung 1. Dulu dihitung dari
    // jumlah anak view di dalamnya (extraKids), dan wadah yang berlapis (latar + isi + overlay) terbaca 3 kartu,
    // sehingga angka "N Notifications" naik 3 untuk satu notifikasi sistem. Tata letak juga memperlakukan wadah itu
    // sebagai satu kartu, jadi hitungannya sekarang sama dengan yang tampil.
    // skip = kartu media player yang dipisah dari notification center (tidak ikut dihitung)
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

    // Kumpulkan kartu yang ikut ditata, urut dari atas.
    // Kartu INVISIBLE (disembunyikan sistem karena batas jumlah) hanya dimunculkan lagi kalau fitur unlimit
    // aktif, dan hanya kalau kartu itu sedang tidak di-swipe. Sekali dimunculkan, kartu tidak dibolak-balik
    // lagi tiap frame (penyebab flick berulang).
    // skip = kartu media player yang dipisah dari notification center (tidak diambil, tidak dimunculkan)
    private fun collectCards(g: ViewGroup, skip: View? = null): ArrayList<Pair<View, Float>> {
        val shown = ArrayList<Pair<View, Float>>()
        val hidden = ArrayList<View>()
        val now = SystemClock.uptimeMillis()
        val unlimit = shouldUnlimit()
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c === skip) continue
            if (!isLaidOut(c)) continue
            // kartu yang sengaja kita sembunyikan (fade in belum sampai giliran) tetap kartu yang ditata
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
        // Urutan kartu dikunci selama dock terlihat. SystemUI terus menggeser/mengukur ulang baris, dan kalau
        // urutan (baseOfY) ikut berubah, kartu bertukar slot dan terlihat melompat (flick).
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

    // Jaring pengaman: kalau hook setter batas tidak kena (nama method beda di ROM ini), field int batasnya
    // di stack diangkat langsung ke 99. -1 (tanpa batas) dibiarkan.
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

    // daftar semua anak stack untuk debug (logcat | grep IOSLock | grep children)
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

    // debug: class background tiap bagian kartu (sekali saja), untuk mencari tahu blur apa yang dipakai kartu
    // (logcat | grep IOSLock | grep cardBg)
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

    private fun aOf(p: Float): Float = min(p, 1f)
    // boleh sampai 1.06: pantulan pegas melewati keadaan 3 sedikit (dipakai applyStack sebagai geser seragam)
    private fun qOf(p: Float): Float = (p - 1f).coerceIn(0f, 1.06f)

    private fun progressToDist(p: Float): Float {
        val l1 = Config.rangeDp
        val l2 = Config.stage2Dp
        return if (p <= 1f) p * l1 else l1 + (p - 1f) * l2
    }

    private fun distToProgress(d: Float): Float {
        val l1 = Config.rangeDp
        val l2 = Config.stage2Dp
        return if (d <= l1) d / l1 else 1f + (d - l1) / l2
    }

    // ---- sentuhan ----

    private fun handleTouch(p: XC_MethodHook.MethodHookParam) {
        val ev = p.args[0] as? MotionEvent ?: return
        val root = p.thisObject as? View ?: return
        if (!Config.gesture) { if (applied) { progress = 0f; scrollY = 0f; applyState() }; return }
        val dm = root.resources.displayMetrics
        val d = dm.density
        val a = ev.actionMasked

        lastTouchAt = SystemClock.uptimeMillis()
        if (a == MotionEvent.ACTION_DOWN) {
            armWatchdog()
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            // setelah event ini selesai diproses: kalau kartu menggantung di tengah (animasi terputus sentuhan),
            // lanjutkan ke keadaan terdekat
            mainHandler.post { settleIfMid() }
        }

        // slider di tepi kanan (keadaan 3): seret untuk menggulir daftar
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

        // v0.52: media player sedang menutup lalu pil disentuh: selesaikan penutupan seketika (dulu animasi dibatalkan
        // di tengah jalan, mode media tertinggal, dan geser horizontal pil ditelan sehingga tidak bisa kembali ke
        // pil notifikasi)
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

        // mode media (B): kartu media player tidak bisa dihapus. Geser horizontal ditelan (dan sistem dibatalkan),
        // ketukan kontrol media tetap jalan; geser vertikal untuk menutup dock tetap jalan.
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
            // sentuhan tepat di dalam pil (dengan margin kecil)
            val pg = pillGeo
            val pm = 10f * d
            val inRect = ev.rawX >= pg[0] - pm && ev.rawX <= pg[0] + pg[2] + pm &&
                ev.rawY >= pg[1] - pm && ev.rawY <= pg[1] + pg[3] + pm
            // tanpa kartu sama sekali, atau saat layar PIN tampil: biarkan sentuhan asli.
            // Pil boleh disentuh walau jatuh di zona bawah (bottomZone).
            tracking = locked && onKeyguardState() && hasCards() && !bouncerHook && !scanBouncer(root) &&
                (ev.rawY < dm.heightPixels - Config.bottomZoneDp * d || (Config.pillOn && progress < 0.04f && inRect))
            // mulai sentuhan di zona pil (ada media player ATAU ada notifikasi). Zona geser kanan/kiri meluas ke atas
            // pil (dari pillZoneTopFrac sampai tepi bawah pil); ketukan hanya di dalam pil:
            // halaman media = buka media player saja, halaman jumlah = buka Notification Center.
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
            // jejak diagnosa kalau pil disentuh tapi tidak bereaksi (logcat | grep IOSLock | grep pilDown)
            if (inRect) {
                logT("pilDown", "tracking=$tracking pillTouch=$pillTouch solo=$soloMedia p=${"%.2f".format(progress)} media=$mediaAvailable count=$lastCount t=${"%.2f".format(pillMediaT)}", discrete = true)
            }
            return
        }
        if (!tracking) return

        if (a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_UP) velocityTracker?.addMovement(ev)

        // slide horizontal di pil / di atas pil: halaman jumlah <-> mini media player.
        // Kalau tidak ada media player, tidak ada halaman media untuk dituju.
        if (pillTouch && !pillTaken && a == MotionEvent.ACTION_MOVE) {
            val dx = ev.rawX - downX
            val dy = ev.rawY - downY
            val slop = ViewConfiguration.get(root.context).scaledTouchSlop
            if (abs(dx) > slop && abs(dx) > abs(dy) * 1.1f) {
                if (pagesAvailable()) {
                    cancelNativeTouch(p)
                    pillTaken = true
                    animator?.cancel()
                    pillMediaAnim?.cancel()
                    scrollAnimator?.cancel()
                    log("pil: slide mini media")
                } else {
                    // jejak untuk diagnosa kalau geser pil ditolak (logcat | grep IOSLock | grep pilSwipe)
                    logT("pilSwipe", "ditolak: count=$lastCount media=$mediaAvailable solo=$soloMedia p=$progress", discrete = true)
                }
            } else if (abs(dy) > slop && abs(dy) > abs(dx) * 1.2f) {
                pillTouch = false   // swipe vertikal: biarkan gestur notifikasi
            }
            if (abs(dx) > 3f * d || abs(dy) > 3f * d) pillMoved = true
        }
        if (pillTaken) {
            when (a) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - pillStartX
                    val refW = max(pillGeo[2], Config.pillMediaDp * d * 0.85f).coerceAtLeast(1f)
                    pillMediaT = (pillStartT - dx / refW).coerceIn(0f, 1f)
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
                    // v0.51: ambang simetris (A -> B dan B -> A sama-sama cukup ~28% lebar) dan lemparan jari ikut
                    // menentukan. Dulu B -> A butuh ~65% lebar (ambang 0.35 dari ujung B), jadi geser pendek
                    // selalu memantul kembali ke media.
                    val fl = 450f * d
                    val t = pillMediaT
                    val target = when {
                        vx < -fl -> 1f
                        vx > fl -> 0f
                        pillStartT >= 0.5f -> if (t <= 0.72f) 0f else 1f
                        else -> if (t >= 0.28f) 1f else 0f
                    }
                    snapPillMedia(target)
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
                // pil di halaman media (B): swipe naik hanya membuka dock media player, notifikasi lain tidak ikut
                if (up && Config.splitMedia && !soloMedia && progress < 0.04f && pillMediaT >= 0.5f && mediaAvailable) {
                    beginSoloMedia(false)
                }
                log("takeover swipe, base=$baseProgress solo=$soloMedia")
            }
        }

        if (taken) {
            when (a) {
                MotionEvent.ACTION_MOVE -> {
                    // swipe naik melewati keadaan 3 = menggulir daftar (kalau kartu tidak muat)
                    val l12 = Config.rangeDp + Config.stage2Dp
                    val moved = (startY - ev.rawY) / d
                    val dist = progressToDist(baseProgress) + baseScroll / d + moved
                    progress = distToProgress(min(dist, l12).coerceAtLeast(0f)).coerceIn(0f, 2f)
                    // di mode media saja jangan naik ke keadaan 3; cukup tarik ke bawah untuk menutup
                    if (soloMedia) progress = progress.coerceAtMost(1f)
                    scrollY = ((dist - l12) * d).coerceIn(0f, scrollMaxPx)
                    // v0.56: daftar tidak bisa digulir tapi jari masih mendorong naik: dorongan karet (makin jauh makin
                    // berat, mentok di overMaxDp) dipakai applyStack untuk memepatkan tumpukan ke batas atas
                    overPx = if (Config.overBounce && !soloMedia && scrollMaxPx <= 2f && dist > l12) {
                        val maxO = (Config.overMaxDp * d).coerceAtLeast(1f)
                        maxO * (1f - exp(-((dist - l12) * d) / maxO))
                    } else 0f
                    if (scrollMaxPx > 2f && progress >= 1.99f) sliderPoke = true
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
                    // menempel ke keadaan terdekat: 1 (teks), 2 (kartu muncul), 3 (jam kecil).
                    // Kecepatan jari ikut menentukan: satu swipe cepat dari keadaan 1 langsung masuk keadaan 2.
                    // (Dulu harus melewati 35% jarak; kurang dari itu menutup lagi, jadi terasa tersendat dan harus swipe ulang.)
                    val vUp = -v / d
                    val fUp = vUp > Config.flingOpenDpS
                    val fDown = vUp < -Config.flingOpenDpS
                    val openAt = Config.openAt
                    val target = if (soloMedia) {
                        // dibuka lewat swipe dari pil. Sudah terbuka lalu ditarik turun: lepas sebelum penuh = menutup
                        if (baseProgress < 0.5f) { if (fUp || (!fDown && progress >= openAt)) 1f else 0f }
                        else { if (progress < 0.97f) 0f else 1f }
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
                    // target 0 saat mode media aktif harus tetap lewat snap, supaya mode media direset di akhir animasi
                    if (target != progress || (soloMedia && target <= 0.01f)) snap(target)
                    // v0.56: lepas jari saat tumpukan sedang dipepatkan (atau dilempar naik cepat di keadaan 3 dengan
                    // daftar yang tidak bisa digulir): pantul kembali dengan goyang cair, sempat melar sebelum diam
                    if (Config.overBounce && !soloMedia && scrollMaxPx <= 2f && progress >= 1.97f) {
                        val kick = if (fUp) (vUp / 6000f).coerceIn(0f, 1f) * Config.overMaxDp * d * 0.5f else 0f
                        val from = max(overPx, kick)
                        if (from > 1f) springBackOver(from) else overPx = 0f
                    } else overPx = 0f
                    // keadaan 3: lanjut meluncur supaya daftar dan slider tidak terasa berat
                    if (progress >= 1.97f && scrollMaxPx > 2f && abs(v) > 250f && Config.flingFactor > 0f) {
                        flingScroll(-v * Config.flingFactor)
                    }
                }
            }
            p.result = true
            return
        }

        // ketukan pil (hanya kalau tepat di dalam pil):
        // halaman media (B) = buka kartu media player saja; halaman jumlah (A) = buka Notification Center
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

    // ---- pengaman gestur / animasi menggantung ----

    private fun armWatchdog() {
        mainHandler.removeCallbacks(touchWatch)
        mainHandler.postDelayed(touchWatch, 2500L)
    }

    // Kalau 2,4 detik tidak ada sentuhan baru tetapi gestur masih "diambil" (UP / CANCEL tidak pernah sampai ke
    // hook), lepaskan dan tempel ke keadaan terdekat. Ini yang membuat dock / media player bisa menggantung.
    private fun watchdog() {
        try {
            val idle = SystemClock.uptimeMillis() - lastTouchAt
            if (idle < 2400L) {
                mainHandler.postDelayed(touchWatch, 2500L - idle)
                return
            }
            if (taken || pillTaken || sliderDrag) {
                taken = false
                pillTaken = false
                pillTouch = false
                sliderDrag = false
                soloBlock = false
                velocityTracker?.recycle()
                velocityTracker = null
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

    // keluar dari mode media saja: semua penanda mode media dibersihkan sekaligus
    private fun clearSolo() {
        soloMedia = false
        soloCardRef = null
        soloOpenT = 0f
        soloMissAt = 0L
        soloBlock = false
    }

    // Tidak ada animasi dan tidak ada jari, tetapi progress / halaman pil masih di tengah: tempel ke keadaan terdekat
    // (atau lanjutkan target animasi yang tadi terputus sentuhan).
    private fun settleIfMid() {
        try {
            if (taken || pillTaken || sliderDrag || screenOff || aod || !applied) return
            if (animator?.isRunning == true || soloAnim?.isRunning == true) return
            val p = progress
            if (p >= 0f && p <= 2.001f && abs(p - round(p)) > 0.02f) {
                val t = if (soloMedia) {
                    if (p >= 0.5f) 1f else 0f
                } else if (lastSnapTarget in 0f..2f) {
                    lastSnapTarget
                } else {
                    round(p).coerceIn(0f, 2f)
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

    // Kurva tanpa pantulan (pegas teredam kritis): cepat di awal, mendarat halus. Selesai tepat di t = 1.
    private fun settleEase(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x >= 1f) return 1f
        val k = 7.5f
        val v = 1f - exp(-k * x) * (1f + k * x)
        val tail = ((x - 0.88f) / 0.12f).coerceIn(0f, 1f)
        return v + (1f - v) * tail * tail
    }

    // Kurva pegas teredam (bouncy): melewati target sedikit lalu menetap. Besar pantulan diatur
    // debug.ioslock.springdamp (0.68 = ~5%). Selesai tepat di t = 1 (12% terakhir dilumerkan ke 1).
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

    // kecepatan animasi untuk efek jelly (hanya diisi dari animasi lepas-jari)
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

    // selesaikan animasi halaman pil yang sedang jalan dengan melompat ke targetnya (dipakai saat animasi lain mengambil alih)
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
        // mode media saja tetap aktif selama animasi tutup; kartu media mengecil ke pil
        if (target <= 0.01f && soloMedia) {
            // mulai menutup dari tampilan yang sedang terlihat (kalau animasi buka belum selesai)
            if (soloAnim?.isRunning == true) {
                soloAnim?.cancel()
                progress = min(progress, max(soloOpenT, 0f))
            }
            soloOpenT = 1f
        }
        if (target < 1.99f) scrollAnimator?.cancel()
        if (target >= 1.99f && scrollMaxPx > 2f) sliderPoke = true
        lastSnapTarget = target
        val start = progress
        val closing = target <= 0.01f
        // v0.56: menutup (keluar dari mode notifikasi / media player): pil akan memantul cair begitu kembali muncul
        pillWobPending = closing && start > 0.05f
        val an = ValueAnimator.ofFloat(0f, 1f)
        // lebih lambat dari sebelumnya (dulu 250-460 ms) supaya pantulan dan gerak cairnya terlihat
        an.duration = ((560f + 240f * abs(target - start)).coerceAtMost(900f) * Config.animScale).toLong()
        an.interpolator = LinearInterpolator()
        an.addUpdateListener {
            val f = it.animatedValue as Float
            // menutup ke 0: tanpa pantulan (progress tidak boleh negatif); pantulannya ada di pil yang membesar kembali
            val e = if (closing) settleEase(f) else springEase(f)
            progress = (start + (target - start) * e).coerceIn(0f, 2.08f)
            feedJelly(progress)
            applyState()
        }
        var cancelled = false
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                // animasi yang dibatalkan (mis. jari menyentuh lagi) tidak melompat ke target: lanjut dari posisi sekarang
                if (cancelled) return
                stopJelly()
                progress = target
                if (target <= 0.01f) {
                    // v0.51: seluruh penanda mode media dibersihkan, dan halaman pil yang masih bergerak diselesaikan,
                    // supaya pil media bisa langsung digeser lagi ke pil jumlah setelah media player ditutup.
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

    // v0.56: pantulan cair setelah tumpukan dipepatkan (lihat overPx): pegas teredam yang mulai dari dorongan terakhir,
    // melewati nol (tumpukan sempat melar sedikit) lalu diam. Berjalan tiap frame lewat applyState.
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
            // boleh sedikit melewati 0..1: lebar pil memantul (lihat pillRect)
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
                if (applied) { reset(sv, ctx); applied = false }
                if (!locked) { progress = 0f; scrollY = 0f }
                return
            }
            applied = true
            Guard.engaged()
            // mode media (2B) tanpa jari, tanpa animasi, dan progress 0 tidak pernah sah: itu sisa yang menelan geser
            // horizontal pil. Bersihkan tiap frame supaya tidak perlu menunggu watchdog (yang tidak jalan selama
            // pengguna terus menyentuh layar).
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
                    // pantulan mode media: soloOpenT / progress sedikit melewati 1 = kartu naik sedikit lalu turun
                    val qs = (max(soloOpenT - 1f, p - 1f) * 0.5f).coerceIn(0f, 0.06f)
                    applyStack(sv, min(soloOpenT, aOf(p)), qs)
                } else applyStack(sv, aOf(p), qOf(p))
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

    // Lepas pemotongan (clip) di stack dan view induknya supaya pita tumpukan
    // yang berada di luar batas stack tidak ikut terpotong. Nilai asli disimpan untuk dipulihkan.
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

    // ---- tata letak tumpukan ----

    // Hasil tata letak satu keadaan (keadaan 2 atau keadaan 3), per kartu:
    // bottom = tepi bawah kartu setelah diskala, scale = skala kartu,
    // kind: 0 = kartu penuh, 1 = pita tumpukan, 2 = tersembunyi di belakang pita terakhir.
    private class StateLayout(n: Int) {
        val bottom = FloatArray(n)
        val scale = FloatArray(n)
        val kind = IntArray(n)
    }

    private fun powf(b: Float, e: Int): Float = Math.pow(b.toDouble(), e.toDouble()).toFloat()

    // Jarak kumulatif pita ke-m di bawah kartu penuh terakhir. Tiap pita lebih tipis dari pita
    // di depannya (peek * decay^(m-1)), supaya tumpukan terlihat berkedalaman dan proporsional.
    private fun bandOffset(m: Int, peek: Float, decay: Float): Float {
        if (m <= 0) return 0f
        if (decay >= 0.999f) return m * peek
        return peek * (1f - powf(decay, m)) / (1f - decay)
    }

    // Tata letak keadaan 2 (mode pita, dipakai kalau dockstack2 0): kartu depan penuh, sisanya menumpuk
    // di belakangnya sebagai pita. limit: posisi tepi bawah pita TERAKHIR (garis merah).
    private fun layoutState(
        baseYs: FloatArray, hs: FloatArray, top: Float, gap: Float,
        maxFull: Int, maxBands: Int, limit: Float, minPeek: Float, maxFrac: Float,
        decay: Float, scaleStep: Float
    ): StateLayout {
        val n = baseYs.size
        val out = StateLayout(n)

        // tepi bawah kartu ke-i kalau dibentangkan (jarak asli antar kartu + gap tambahan)
        fun spread(i: Int): Float = top + (baseYs[i] - baseYs[0]) + i * gap + hs[i]

        // berapa kartu yang tampil penuh (minimal satu); pita dihitung dengan ketebalan minimal
        var k = 0
        for (i in 0 until min(maxFull.coerceAtLeast(1), n)) {
            val bands = min(n - 1 - i, maxBands)
            if (spread(i) + bandOffset(bands, minPeek, decay) <= limit) k = i + 1 else break
        }
        if (k < 1) k = 1
        val lastIdx = k - 1
        val lastBottom = spread(lastIdx)

        // ketebalan pita: dihitung supaya pita terakhir berakhir tepat di limit (garis merah)
        val nb = min(n - k, maxBands)
        var peek = minPeek
        if (nb > 0) {
            var minH = Float.MAX_VALUE
            for (i in k until n) minH = min(minH, hs[i])
            val room = (limit - lastBottom) / bandOffset(nb, 1f, decay)
            peek = min(maxFrac * minH, room).coerceAtLeast(minPeek)
        }

        for (i in 0 until n) {
            if (i < k) {
                out.bottom[i] = spread(i)
                out.scale[i] = 1f
                out.kind[i] = 0
            } else {
                val j = i - lastIdx
                val jj = min(j, maxBands)
                out.bottom[i] = lastBottom + bandOffset(jj, peek, decay)
                out.scale[i] = 1f - scaleStep * jj
                out.kind[i] = if (j > maxBands) 2 else 1
            }
        }
        return out
    }

    // Tata letak tanpa tumpukan: semua kartu tampil penuh, berurutan dengan jarak kecil (gap).
    private fun layoutList(hs: FloatArray, top: Float, gap: Float): StateLayout {
        val n = hs.size
        val out = StateLayout(n)
        var y = top
        for (i in 0 until n) {
            y += hs[i]
            out.bottom[i] = y
            out.scale[i] = 1f
            out.kind[i] = 0
            y += gap
        }
        return out
    }

    // Tempatkan kartu S (semua kartu di belakang kartu penuh / pita terakhir) sebagai tumpukan tipis di bawah baseBottom.
    // Tepi bawah kartu TERAKHIR dipaskan persis di limit, yaitu garis bawah yang sama dengan keadaan 3,
    // berapa pun tinggi kartu depannya. Kartu S di antaranya menumpuk dengan kurva yang sama seperti dock keadaan 3.
    // Kalau ruangnya kurang dari minDock, tumpukan tetap setebal minDock supaya masih terlihat.
    private fun placeDock(
        out: StateLayout, from: Int, baseBottom: Float, baseScale: Float, hs: FloatArray, gap: Float,
        limit: Float, minDock: Float, ref: Float, dScale: Float
    ) {
        val n = hs.size
        if (from >= n) return
        val off = FloatArray(n)
        var o = 0f
        for (i in from until n) {
            o += hs[i] + gap
            off[i] = o
        }
        val dock = max(limit - baseBottom, minDock)
        val c = dock * 1.3f
        val lastRaw = 1f - exp(-off[n - 1] / c)
        for (i in from until n) {
            val raw = 1f - exp(-off[i] / c)
            out.bottom[i] = baseBottom + dock * (if (lastRaw > 0.001f) raw / lastRaw else raw)
            out.scale[i] = baseScale * (1f - dScale * min(1f, off[i] / ref))
            out.kind[i] = 1
        }
    }

    // Tata letak keadaan 2 gaya "dock": 'full' kartu depan tampil penuh (100%), semua kartu sesudahnya (S)
    // menumpuk tipis di bawah kartu penuh terakhir dan kartu paling bawah berakhir PERSIS di limit (lihat placeDock).
    // Kartu penuh TIDAK pernah dinaikkan: posisi atasnya tetap di top. Kalau totalnya lebih tinggi dari ruang
    // yang tersedia (sampai limit, dikurangi minDock), jarak antar kartu penuh dikecilkan; kalau masih kurang,
    // jaraknya boleh negatif sampai overlapMax (kartu menumpuk sedikit di belakang kartu di depannya).
    // Kalau masih kurang juga, applyStack mengurangi jumlah kartu penuh (full), jadi kartu di bawahnya jadi S.
    // frontScale: skala kartu penuh terakhir (di depan tumpukan), hanya kalau memang ada kartu di belakangnya.
    private fun layoutDockStack(
        hs: FloatArray, top: Float, gap: Float, full: Int,
        limit: Float, ref: Float, dScale: Float, frontScale: Float, minDock: Float, overlapMax: Float
    ): StateLayout {
        val n = hs.size
        val out = StateLayout(n)
        val k = full.coerceIn(1, n)

        var sumH = 0f
        for (i in 0 until k) sumH += hs[i]
        val reserve = if (n > k) minDock else 0f
        val avail = limit - reserve - top
        val g = if (k > 1) ((avail - sumH) / (k - 1)).coerceIn(-overlapMax, gap) else gap

        var y = top
        for (i in 0 until k) {
            y += hs[i]
            out.bottom[i] = y
            // kartu penuh terakhir hanya membesar kalau memang ada kartu di belakangnya
            out.scale[i] = if (i == k - 1 && n > k) frontScale else 1f
            out.kind[i] = 0
            y += g
        }
        placeDock(out, k, out.bottom[k - 1], 1f, hs, gap, limit, minDock, ref, dScale)
        return out
    }

    // Apakah 'full' kartu depan masih muat dari top sampai limit (dengan sisa minDock untuk tumpukan S kalau
    // masih ada kartu di belakangnya), setelah jarak antar kartu dikecilkan sampai -overlapMax.
    private fun dockFits(
        hs: FloatArray, top: Float, full: Int, limit: Float, minDock: Float, overlapMax: Float
    ): Boolean {
        val n = hs.size
        val k = full.coerceIn(1, n)
        var sum = 0f
        for (i in 0 until k) sum += hs[i]
        val avail = limit - (if (n > k) minDock else 0f) - top
        return if (k > 1) (avail - sum) / (k - 1) >= -overlapMax else sum <= avail
    }

    // Seberapa jauh kartu ke-i sudah keluar dari titik asal pada kemajuan a (0..1) animasi buka tumpukan:
    // kartu depan keluar lebih dulu, kartu di belakangnya menyusul, kartu terakhir paling akhir.
    private fun openProgress(i: Int, n: Int, a: Float, lag: Float): Float {
        val l = if (n > 1) lag.coerceIn(0f, 0.8f) else 0f
        val start = if (n > 1) l * i / (n - 1) else 0f
        val t = ((a - start) / (1f - l)).coerceIn(0f, 1f)
        return t + (t * t * (3f - 2f * t) - t) * 0.5f
    }

    // Gabungkan keadaan 2 (la) dan keadaan 3 (lb) jadi posisi tiap kartu pada kemajuan (a, q).
    // Kartu ke-1..3 (index 0..2) bergerak bertahap dan tetap berurutan.
    // Kartu ke-4 dan seterusnya TERKUNCI di posisi keadaan 2 (la) sampai kartu di depannya mencapai
    // lockAt dari geraknya; lalu mulai bergerak sendiri ke posisi keadaan 3 (lb).
    // Saat a < 1 (animasi buka tumpukan, keadaan 1 -> 2) semua kartu berangkat dari satu titik asal
    // (origin = tepi bawah pil, atau dasar tumpukan kalau pil mati) lalu keluar bergantian ke posisinya di keadaan 2.
    // outOpen = seberapa jauh kartu sudah keluar dari titik asal (0 = masih di pil, 1 = sudah di posisi keadaan 2);
    // ukuran dan geser horizontal kartu saat animasi buka dihitung di applyStack dari nilai ini.
    private fun composeStack(
        la: StateLayout, lb: StateLayout, a: Float, q: Float, stagger: Float,
        openStagger: Float, origin: Float, outBottom: FloatArray, outScale: FloatArray, outOpen: FloatArray,
        outFinal: FloatArray
    ) {
        val n = outBottom.size
        val lag = stagger.coerceIn(0f, 0.8f)
        val lockAt = Config.lockAt.coerceIn(0.05f, 0.95f)
        val m = n - 1

        // progres tiap kartu: 0 = masih di posisi keadaan 2, 1 = sudah di posisi keadaan 3
        val e = FloatArray(n)
        // q saat kartu sebelumnya mencapai lockAt (dipakai sebagai gerbang kartu berikutnya)
        var gate = 0f
        for (i in 1 until n) {
            val start: Float
            val span: Float
            if (i <= 2) {
                start = if (m > 1) lag * (i - 1) / (m - 1) else 0f
                span = 1f - lag
            } else {
                start = gate.coerceAtMost(0.999f)
                span = 1f - start
            }
            val t = ((q - start) / span).coerceIn(0f, 1f)
            // campuran linear (mengikuti jari) dan smoothstep (awal/akhir lembut)
            e[i] = t + (t * t * (3f - 2f * t) - t) * 0.5f
            gate = start + lockAt * span
        }

        var prev = la.bottom[0] + (lb.bottom[0] - la.bottom[0]) * q
        outBottom[0] = prev
        outScale[0] = 1f
        for (i in 1 until n) {
            val ei = e[i]
            if (i <= 2) {
                // kartu 2 dan 3: berurutan, mengikuti kartu di depannya
                val dA = la.bottom[i] - la.bottom[i - 1]
                val dB = lb.bottom[i] - lb.bottom[i - 1]
                val cap = max(la.bottom[i], lb.bottom[i])
                prev = min(prev + dA + (dB - dA) * ei, cap)
                outBottom[i] = prev
                outScale[i] = la.scale[i] + (lb.scale[i] - la.scale[i]) * ei
            } else {
                // kartu ke-4 dan seterusnya: tidak mengikuti kartu di depan, posisinya absolut
                outBottom[i] = la.bottom[i] + (lb.bottom[i] - la.bottom[i]) * ei
                outScale[i] = la.scale[i] + (lb.scale[i] - la.scale[i]) * ei
            }
        }

        for (i in 0 until n) outFinal[i] = outBottom[i]
        for (i in 0 until n) outOpen[i] = 1f
        if (a < 1f) {
            for (i in 0 until n) {
                val aI = if (i == 0) (a * Config.firstSpeed.coerceIn(1f, 5f)).coerceAtMost(1f) else a
                val ea = openProgress(i, n, aI, openStagger)
                outOpen[i] = ea
                outBottom[i] = origin + (outBottom[i] - origin) * ea
            }
        }
    }

    // ---- morph bentuk kartu saat dock dibuka / ditutup ----

    // Outline kapsul->kartu: dipasang sementara di baris notifikasi (clipToOutline), dikembalikan setelah animasi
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

    // radius sudut kartu normal (px): dari kartu itu sendiri kalau bisa dibaca, kalau tidak pakai cadangan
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

    // ea 0 = kapsul seukuran pil di pusat kartu; ea 1 = kartu penuh. Ukuran area potong dan radius sudut
    // berubah mulus; radius dibatasi setengah sisi terpendek supaya tetap kapsul di awal.
    // Cairan: tinggi tumbuh lebih dulu (ease-out), lebar menyusul (smoothstep), jadi bentuknya seperti tetesan
    // yang memanjang lalu melebar, dan tidak lama bertahan sebagai garis tipis selebar kartu.
    // v0.51: sBase = skala kartu di keadaan 2, u = skala yang sedang dipakai (u <= sBase selama isi tumbuh dari
    // kapsul, lihat openGrow di applyStack). Lebar kapsul di LAYAR tetap pil -> kartu penuh (pillW + (w * sBase - pillW) * tw);
    // kalau isi sudah diskala supaya pas di lebar itu (u = lebar kapsul / w), seluruh lebar isi terlihat dan hanya
    // tinggi + sudut yang terbuka, jadi isi tidak lagi tampak "dimasker" dalam ukuran penuh.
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

    // Terapkan ulang efek tiap frame (sebelum digambar), supaya posisi
    // tidak ditimpa lagi oleh stack notifikasi bawaan.
    private fun ensureDrawHook(sv: View) {
        val vto = sv.viewTreeObserver
        if (!vto.isAlive) return
        // daftarkan ulang kalau stack pindah window / ViewTreeObserver berganti
        if (drawHookView?.get() === sv && drawVto?.get() === vto) return
        drawVto?.get()?.let { if (it.isAlive) it.removeOnPreDrawListener(drawListener) }
        vto.addOnPreDrawListener(drawListener)
        drawHookView = WeakReference(sv)
        drawVto = WeakReference(vto)
    }

    private fun smooth01(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // v0.53: kemajuan fade-in kartu depan, TERHUBUNG dengan fade-out pil. Rentangnya sama dengan pillFade(a)
    // (bawaan: a = pillFadeFrom..pillFadeTo), sehingga 1 - pillFade(a) == linkedFade(a): saat pil makin transparan,
    // kartu makin tampil pada kecepatan yang sama. Berlaku juga terbalik saat menutup.
    // shift = geseran jendela fade ke belakang (satuan a); 0 untuk kartu 1 dan 2.
    private fun linkedFade(a: Float, shift: Float = 0f): Float {
        val from = Config.cardFadeFrom
        val to = max(Config.cardFadeTo, from + 0.05f)
        return ((a - from - shift) / (to - from)).coerceIn(0f, 1f)
    }

    // Kemunculan bertahap kartu ke-i saat dock dibuka (a < 1), 0 = transparan penuh, 1 = tampil penuh.
    // v0.53: kartu 1 dan 2 memudar masuk mengikuti pil (linkedFade), bukan menunggu kemajuan buka masing-masing.
    // v0.54: kartu 3 dst. memakai jendela fade yang sama tetapi digeser ke belakang (backFadeDelay untuk kartu 3,
    // ditambah backFadeStep per kartu berikutnya), jadi muncul lebih lambat dan bergantian seperti tumpukan.
    // Geseran dibatasi agar jendela terakhir selesai sebelum a = 0.9.
    // v0.55: mode media saja (kartu media player, 2B) sekarang ikut: kartunya memakai jendela fade kartu 1 dan 2
    // (linkedFade), jadi memudar masuk tepat saat pil mini media memudar keluar, dan isinya ikut tumbuh dari
    // kapsul lewat openGrow (ea yang sama dengan kartu 1). Matikan hanya untuk media: setprop debug.ioslock.mediafade 0
    private fun openFadeOf(i: Int, n: Int, a: Float, opens: FloatArray): Float {
        if (!Config.openFade || a >= 0.999f || n <= 0) return 1f
        if (soloMedia) return if (Config.mediaOpenFade) linkedFade(a) else 1f
        if (i < 2) return linkedFade(a)
        val maxShift = (0.9f - max(Config.cardFadeTo, Config.cardFadeFrom + 0.05f)).coerceAtLeast(0f)
        val shift = (Config.backFadeDelay + Config.backFadeStep * (i - 2)).coerceIn(0f, maxShift)
        return linkedFade(a, shift)
    }

    // alpha kartu menurut sistem (bukan alpha yang kita pasang untuk fade in), dipakai isReal supaya kartu yang
    // sedang transparan karena fade in tidak dianggap hilang
    private fun sysAlpha(c: View): Float {
        val st = fadeState[c]
        return if (st != null && abs(c.alpha - st[1]) < 0.01f) st[0] else c.alpha
    }

    // f < 0.02: kartu disembunyikan (INVISIBLE, tiap frame, seperti kartu media) supaya blur latar kartu yang tidak ikut
    // memudar bersama alpha pun tidak tampak; 0.02..1: alpha = alpha asli * f; 1: dipulihkan.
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
                // sistem mengubah alpha kartu: ingat nilai barunya sebagai alpha asli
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

    // a: 0..1 animasi buka tumpukan: semua kartu keluar bergantian dari pil "N Notifications" sambil
    //    membesar dari ukuran pil ke ukuran keadaan 2 (dan sebaliknya, mengecil masuk ke pil saat ditutup).
    //    Pilnya sendiri hanya membesar sedikit + naik sedikit lalu memudar (lihat updatePill).
    //    Kalau pil dimatikan (pill 0): keluar dari titik di garis originFrac dengan skala awal openScale.
    // qIn: 0..1 jam mengecil dan daftar naik. Boleh sampai 1.06 (pantulan melewati keadaan 3): kelebihannya
    //    dipakai sebagai geser naik seragam semua kartu, jadi tidak ada kartu yang saling menimpa.
    // Keadaan 2 (q=0): kartu penuh sebanyak full2, sisanya menumpuk di belakang kartu penuh terakhir
    // seperti dock keadaan 3 (dockStack2). Kalau dockStack2 mati, kartu di belakang jadi pita (layoutState).
    // Kalau kartu <= noStack2 dan muat, semua kartu penuh tanpa tumpukan.
    // Kalau kartu penuh tidak muat sampai garis (mis. kartu depan media player), jumlah kartu penuh dikurangi dan
    // kartu di bawahnya menumpuk sebagai S, sama seperti notifikasi lain. Kartu paling bawah selalu tepat di garis
    // bawah yang sama dengan keadaan 3.
    // Keadaan 3 (q=1): semua kartu penuh dengan jarak kecil; atas dipotong di garis dengan fade. Kartu yang melewati batas bawah
    // (listBottomFrac) tetap kecil dan menumpuk di bawah ("dock") sampai daftar di-swipe naik atau slider digeser.
    // Wallpaper digelapkan sedikit saat masuk keadaan 3.
    // Media player (splitMedia): kartunya TIDAK ikut tumpukan notification center. Di mode media saja (soloMedia,
    // keadaan 2B) hanya kartu itu yang tampil, dengan tepi bawah tepat di garis bawah keadaan 2 (bottom2Frac)
    // seperti tumpukan notifikasi di A, tanpa teks "Notification Center".
    private fun applyStack(sv: View, a: Float, qIn: Float) {
        val q = qIn.coerceIn(0f, 1f)
        val dm = sv.resources.displayMetrics
        val d = dm.density
        // saat tersembunyi, stack tidak boleh menerima sentuhan
        sv.visibility = if (a < 0.02f) View.INVISIBLE else View.VISIBLE
        // status dock terlihat / terbuka penuh (dipakai untuk mengunci urutan dan menjaga kartu yang sedang dikelola)
        stackOpen = a > 0.02f
        stackLocked = a >= 0.98f
        sv.translationY = 0f
        val g = sv as? ViewGroup ?: return
        freeClip(sv)
        ensureDrawHook(sv)
        liftLimit(sv)
        val loc = IntArray(2)
        sv.getLocationOnScreen(loc)

        // debug: kondisi semua anak stack (sebelum kartu tersembunyi dimunculkan lagi)
        val nowMs = SystemClock.uptimeMillis()
        if (nowMs - lastChildDump > 500) {
            lastChildDump = nowMs
            logT("children", dumpChildren(g), discrete = true)
        }

        val mediaRow = refreshMedia(g)
        val split = Config.splitMedia
        // di luar mode media saja, kartu media dilewati: tidak ikut ditata, dihitung, atau dimunculkan lagi
        // mode media (B): HANYA kartu media. collectCards tidak dipakai karena ia memunculkan lagi kartu
        // INVISIBLE (notifikasi state A ikut tampil sesaat = kedip).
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
                // kartu media hilang sesaat (bind ulang) tidak langsung menutup mode media: beri jeda 450 ms.
                // Kalau memang hilang, tutup mode media DAN reset progress (dulu progress tertinggal di 1 =
                // Notification Center penuh terbuka tanpa diminta).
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
            // media player dipisah dari notification center: kartunya disembunyikan SETIAP frame (termasuk saat
            // notifikasi baru datang dan sistem menampilkan ulang baris), dipulihkan di reset
            if (mediaRow.visibility != View.INVISIBLE) mediaRow.visibility = View.INVISIBLE
            hiddenMediaRef = WeakReference(mediaRow)
        }

        // Perubahan jumlah kartu yang cuma 1-2 frame (SystemUI bind ulang baris, mis. count notifikasi naik/turun)
        // tidak dipakai dulu. JANGAN return di sini: return = frame tanpa tata letak, sedangkan sistem baru saja
        // mereset translation/scale/visibility baris = kartu tampil dengan tata letak bawaan 1 frame (kedip).
        // Selama menunggu, pakai daftar kartu terakhir yang sudah dikonfirmasi.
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
        // garis bawah keadaan 2 (sama dengan batas bawah keadaan 3 secara default)
        val bottom2 = dm.heightPixels * Config.bottom2Frac
        val smallTop = dm.heightPixels * Config.smallFrac
        // pantulan melewati keadaan 3: geser naik seragam (px) untuk semua kartu dan label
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
        val minPeek = Config.minPeekDp * d
        val slide = (1f - a) * Config.slideDp * d

        val baseYs = FloatArray(n) { cards[it].second }
        val hs = FloatArray(n) { visH(cards[it].first) }
        val decay = Config.bandDecay.coerceIn(0.3f, 1f)
        val step = Config.scaleStep.coerceIn(0f, 0.12f)

        // posisi atas kartu keadaan 2: normal di restTop. Mode media saja (2B): tepi bawah kartu media
        // tepat di garis bawah yang sama dengan keadaan 2 di A (bottom2), jadi kartunya turun ke garis itu.
        val top2 = if (soloMedia) bottom2 - hs[0] + Config.soloDownDp * d else restTop

        // keadaan 2: tanpa tumpukan kalau kartunya sedikit (dan muat sampai garis), selain itu bertumpuk
        val list2 = if (n <= Config.noStack2) {
            layoutList(hs, top2, Config.gap2Dp * d).takeIf { it.bottom[n - 1] <= bottom2 }
        } else null
        val la = when {
            list2 != null -> list2
            // keadaan 2 gaya dock: kartu penuh sebanyak full2, sisanya menumpuk di belakang kartu penuh terakhir
            Config.dockStack2 -> {
                val refPx = (Config.dockRefDp * d).coerceAtLeast(1f)
                val dScale = Config.dockScale.coerceIn(0f, 0.3f)
                val overlapPx = Config.overlap2Dp * d
                // jumlah kartu penuh = sebanyak yang muat sampai garis (maksimal full2). Kalau kartu depan tinggi
                // (mis. media player), kartu penuh berkurang dan kartu di bawahnya menumpuk sebagai S seperti biasa.
                var full = min(Config.full2.coerceAtLeast(1), n)
                while (full > 1 && !dockFits(hs, top2, full, bottom2, minPeek, overlapPx)) full--
                layoutDockStack(
                    hs, top2, Config.gap2Dp * d, full, bottom2, refPx, dScale,
                    Config.front2Scale.coerceIn(1f, 1.2f), minPeek, overlapPx
                )
            }
            else -> layoutState(baseYs, hs, top2, 0f, Config.full2, Config.bands2, bottom2,
                minPeek, Config.peekMaxFrac.coerceIn(0.3f, 1f), decay, step)
        }

        // keadaan 3: semua kartu penuh berurutan dengan jarak kecil
        val lb = layoutList(hs, smallTop, Config.gap3Dp * d)

        // jarak gulir maksimum keadaan 3: isi daftar yang melewati batas bawah
        scrollMaxPx = max(0f, lb.bottom[n - 1] - limit)
        if (q < 0.999f) scrollY = 0f
        scrollY = scrollY.coerceIn(0f, scrollMaxPx)
        val scroll = scrollY

        // updateLabels juga menghitung ulang pillGeo (geometri pil), jadi harus dipanggil sebelum titik asal dihitung
        updateLabels(sv, a, targetTop, count)

        // titik asal animasi buka. Pil nyala: tepi bawah pil (kartu diskala ke ukuran pil, jadi pusat kartu = pusat pil).
        // Pil mati: dasar tumpukan keadaan 2, minimal originFrac (garis merah).
        val pg = pillGeo
        val toPill = Config.pillOn && pg[2] > 1f && pg[3] > 1f
        var origin: Float
        if (toPill) {
            origin = pg[1] + pg[3]
        } else {
            origin = dm.heightPixels * Config.originFrac
            for (i in 0 until n) origin = max(origin, la.bottom[i])
        }
        val pillCX = pg[0] + pg[2] / 2f
        val pillCY = pg[1] + pg[3] / 2f
        val openScale = Config.openScale.coerceIn(0.2f, 1f)

        val bottoms = FloatArray(n)
        val scales = FloatArray(n)
        val opens = FloatArray(n)
        val finals = FloatArray(n)
        composeStack(la, lb, a, q, Config.stagger, Config.openStagger, origin, bottoms, scales, opens, finals)

        // v0.53: alpha container hanya naik cepat (penuh di a = 0.125). Dulu di sini ada kurva lambat yang
        // dikalikan lagi dengan fade tiap kartu (applyCardFade) sehingga kartu baru terlihat jelas jauh setelah pil
        // hilang. Sekarang fade-in diatur sepenuhnya per kartu lewat openFadeOf (terhubung dengan pil).
        sv.alpha = if (soloMedia || a >= 0.999f) 1f else (a * 8f).coerceAtMost(1f)

        // gulir + "dock": kartu yang melewati batas bawah tetap kecil dan menumpuk setebal dock.
        // Makin dekat ujung gulir, dock makin tipis, sehingga di ujung kartu terakhir tampil penuh di batas bawah.
        val dock = if (scrollMaxPx > 0f) min(Config.dockDp * d, scrollMaxPx - scroll) else 0f
        val fullLimit = limit - dock
        val ref = (Config.dockRefDp * d).coerceAtLeast(1f)
        val dScale = Config.dockScale.coerceIn(0f, 0.3f)
        for (i in 0 until n) {
            var b = bottoms[i] - scroll - bump
            var sc = scales[i]
            if (q > 0f && scrollMaxPx > 0f) {
                val o = b - fullLimit
                if (o > 0f) {
                    val nb = if (dock < 1f) fullLimit else fullLimit + dock * (1f - exp(-o / (dock * 1.3f)))
                    val ns = sc * (1f - dScale * min(1f, o / ref))
                    b += (nb - b) * q
                    sc += (ns - sc) * q
                }
            }
            bottoms[i] = b
            scales[i] = sc
        }

        // efek jelly: selama animasi lepas-jari, kartu sedikit memanjang searah gerak (dan menyempit di lebar),
        // mengikuti kecepatan animasi; saat pantulan berbalik arah, bentuknya ikut bergoyang. Tanpa animasi = 0.
        val animRunning = animator?.isRunning == true || soloAnim?.isRunning == true
        val jl = if (animRunning) min(abs(jellyV) * 0.02f, 0.05f) * Config.jelly else 0f
        // v0.56: pepat cair tumpukan di keadaan 3 yang tidak bisa digulir: seluruh tumpukan diskala ke arah batas atas
        // (smallTop), jadi tepi atasnya TIDAK bergeser; positif = memendek, negatif = melar (saat memantul kembali)
        val sq = if (q >= 0.999f && scrollMaxPx <= 2f && !soloMedia && overPx != 0f) {
            ((overPx / (Config.overMaxDp * d).coerceAtLeast(1f)) * Config.overSquish).coerceIn(-0.12f, 0.3f)
        } else 0f

        // info untuk debug: logcat | grep IOSLock (hanya kalau debug.ioslock.verbose 1)
        val verbose = Config.verbose
        val sb = StringBuilder()
        if (verbose) sb.append("n=$n q=${"%.2f".format(q)} scroll=${scroll.toInt()}/${scrollMaxPx.toInt()}")

        var rightEdge = 0f
        for (i in 0 until n) {
            val card = cards[i].first
            val baseY = cards[i].second
            val baseZ = baseOfZ(card)
            val h = hs[i]                                       // jarak tumpukan (stabil, dari cache)
            val real = h.coerceAtLeast(1f)                      // pivot dan pusat memakai tinggi yang sama dengan tata letak
            rightEdge = max(rightEdge, (loc[0] + card.right).toFloat())

            val kind = if (q < 0.5f) la.kind[i] else lb.kind[i]
            val s = scales[i]

            // pusat alami memakai tinggi NYATA, pivot juga, supaya skala tidak meleset
            val naturalCenter = loc[1] + baseY + real / 2f

            // animasi buka (ea 0..1). Mode morph (pil nyala): area potong berbentuk kapsul seukuran pil yang melebar
            // sampai seukuran kartu sambil sudutnya kembali ke bentuk semula (lihat applyMorph), jadi terlihat
            // seolah pilnya yang berubah menjadi notifikasi. Pusat kartu bergerak dari pusat pil ke posisinya.
            // v0.51: (1) ISI kartu ikut tumbuh: diskala seragam (cs, tanpa gepeng) sehingga lebar isi selalu pas dengan
            // lebar kapsul yang sedang melebar, lalu membesar ke ukuran normal (matikan: debug.ioslock.opengrow 0).
            // (2) kartu di belakang berangkat sedikit lebih rendah (openDepthDp) lalu naik ke posisinya, jadi sejak awal
            // buka sudah terlihat seperti tumpukan, dan kartu depan tidak jauh mendahului (openStagger lebih kecil).
            // Mode lama (pil mati): skala non-seragam dari openScale.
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
                        // lebar kapsul di layar (pil -> kartu penuh) dibagi lebar kartu penuh = skala isi agar pas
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
                center = bottoms[i] - h * bsy / 2f
            }
            // v0.56: pepat cair di keadaan 3 (lihat overPx): kartu memendek dan sedikit melebar (sq < 0 = melar)
            val sx = bsx * (1f - jl * 0.7f) * (1f + sq * Config.overWide)
            val sy = bsy * (1f + jl) * (1f - sq)
            if (verbose) {
                sb.append(" [").append(card.javaClass.simpleName.take(14)).append(" k=").append(kind)
                    .append(" h=").append(card.height).append("/").append(h.toInt()).append("]")
            }

            val centerQ = if (sq != 0f) smallTop + (center - smallTop) * (1f - sq) else center
            val wy = baseY + (centerQ + slide - naturalCenter)
            // kartu yang lebih atas selalu di depan
            val wz = baseZ + (n - i) * 3f * d

            // geser horizontal: pusat kartu menuju pusat pil di awal animasi buka, lalu kembali ke posisi aslinya
            val cardCX = loc[0] + card.left + card.width / 2f
            val wx = if (toPill) ((1f - ea) * (pillCX - cardCX)).coerceIn(-dm.widthPixels * 0.45f, dm.widthPixels * 0.45f) else 0f
            val st = rowState[card]
            val prevWx = if (st != null && st.size > 4) st[4] else 0f
            var appliedWx = prevWx
            if (wx != 0f || prevWx != 0f) {
                // hanya ditimpa kalau translationX masih nilai yang kita pasang sendiri (bukan swipe/sistem)
                if (abs(card.translationX - prevWx) < 0.5f) {
                    card.translationX = wx
                    appliedWx = wx
                }
            }

            card.pivotX = card.width / 2f
            card.pivotY = real / 2f                 // pivot = pusat tinggi nyata
            card.translationY = wy
            card.translationZ = wz
            card.scaleX = sx
            card.scaleY = sy
            if (morphing) applyMorph(card, pg[2], pg[3], s, s * cs, ea, real) else clearMorph(card)
            applyCardFade(card, openFadeOf(i, n, a, opens))

            // potong bagian atas kartu yang ter-scroll melewati garis atas daftar; fade-nya digambar oleh mask.
            // bawah kartu dipotong di tinggi stabil kalau tinggi yang digambar sesaat melonjak (anti flick)
            run {
                val csy = center + slide
                val iy0 = (real / 2f + (smallTop - csy) / s).toInt()
                val bottomClip = if (Config.stable && rawH(card) > h + 2f) h.toInt().coerceIn(1, card.height) else card.height
                val topClip = if (q > 0f && iy0 > 0) min(iy0, bottomClip - 1).coerceAtLeast(0) else 0
                card.clipBounds = if (topClip > 0 || bottomClip < card.height) {
                    Rect(0, topClip, card.width, bottomClip)
                } else null
            }
            rowState[card] = floatArrayOf(baseY, wy, baseZ, wz, appliedWx)
        }

        // slider: tepat di tengah celah antara tepi kartu dan tepi layar
        val gapCenter = if (rightEdge > 0f && rightEdge < dm.widthPixels - 8f * d) {
            (rightEdge + dm.widthPixels) / 2f
        } else dm.widthPixels - 6f * d

        // fade atas, dim wallpaper, slider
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
        // tanpa bayangan hitam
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

        // pil dipasang lebih dulu dari kedua teks, jadi teks selalu tergambar di atas pil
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

    // kemudaran pil dan isinya saat masuk keadaan 2: mulai memudar di a = pillFadeFrom, hilang di a = pillFadeTo
    private fun pillFade(a: Float): Float {
        val from = Config.pillFadeFrom
        val to = max(Config.pillFadeTo, from + 0.05f)
        return (1f - (a - from) / (to - from)).coerceIn(0f, 1f)
    }

    // kemajuan pembesaran + naik pil saat masuk keadaan 2 (0 = ukuran dan posisi diam, 1 = selesai).
    // Mengikuti jari, jadi pakai kurva tanpa pantulan (settleEase), bukan pegas.
    private fun pillGrowT(a: Float): Float =
        if (a > 0.001f) settleEase((a / Config.pillGrowEnd.coerceIn(0.1f, 1f)).coerceIn(0f, 1f)) else 0f

    private fun updateLabels(sv: View, a: Float, targetTop: Float, count: Int) {
        val root = sv.rootView as? ViewGroup ?: return
        ensureLabels(root)
        val lc = labelCenter ?: return
        val ln = labelCount ?: return

        // deteksi media player + metadatanya (dipakai halaman mini media di pil)
        val sg = sv as? ViewGroup
        if (!labelsBlocked(root) && sg != null) refreshMedia(sg)
        lastCount = count
        if (!mediaAvailable && pillMediaT > 0.01f) {
            pillMediaAnim?.cancel()
            pillMediaT = 0f
        }
        // hanya ada media player (tanpa notifikasi lain): pil tetap di halaman media, tidak ada halaman jumlah
        if (Config.splitMedia && mediaAvailable && count == 0 && pillMediaT < 0.99f &&
            pillMediaAnim?.isRunning != true) {
            pillMediaT = 1f
        }

        // geometri pil dihitung selalu (juga saat label disembunyikan): animasi kartu memakainya sebagai titik asal
        pillGeo = pillRect(root, count)

        // layar mati / AOD / layar PIN: kedua teks dan pil disembunyikan (pil dengan fade)
        if (labelsBlocked(root)) {
            hideLabels(fadePill = true)
            return
        }

        val dm = root.resources.displayMetrics
        val d = dm.density
        val rl = IntArray(2)
        root.getLocationOnScreen(rl)
        val mt = pillMediaT.coerceIn(0f, 1f)

        // "Notification Center": rata kiri, muncul di atas daftar. Tidak tampil di mode media saja (2B).
        val a1 = if (soloMedia) 0f else ((a - 0.3f) / 0.5f).coerceIn(0f, 1f)
        lc.visibility = if (a1 > 0.01f) View.VISIBLE else View.INVISIBLE
        lc.alpha = a1
        lc.setTextSize(TypedValue.COMPLEX_UNIT_SP, Config.labelSp)
        lc.setPadding((Config.labelLeftDp * d).toInt(), 0, 0, 0)
        val hc = if (lc.height > 0) lc.height.toFloat() else 26f * d
        lc.translationY = targetTop - rl[1] - hc - 6f * d

        // "N Notification(s)": isi pil halaman A. Saat pil nyala, teks ikut memudar bersama pil (kurva yang sama);
        // pil mati: memudar cepat seperti dulu. countalways 1 = selalu tampil.
        val a2 = if (count > 0) {
            when {
                Config.countAlways -> 1f
                Config.pillOn -> pillFade(a)
                else -> (1f - a * 3f).coerceIn(0f, 1f)
            }
        } else 0f
        ln.visibility = if (a2 > 0.01f && mt < 0.985f) View.VISIBLE else View.INVISIBLE
        ln.alpha = a2 * (1f - mt)
        ln.translationX = -7f * d * mt
        if (count > 0) {
            val t = countText(count)
            if (ln.text.toString() != t) ln.text = t
        }
        val hn = if (ln.height > 0) ln.height.toFloat() else 24f * d
        // teks ikut pil: membesar sedikit dan naik sedikit saat masuk keadaan 2, lalu memudar bersama pil
        val gt = if (Config.pillOn) pillGrowT(a) else 0f
        ln.translationY = dm.heightPixels * Config.countFrac - rl[1] - hn / 2f - Config.pillRiseDp * d * gt
        val ks = 1f + Config.pillGrowScale * gt
        // v0.56: teks ikut goyang cair pil (wobX / wobY = 1 kalau tidak sedang goyang)
        ln.scaleX = ks * (pill?.wobX ?: 1f)
        ln.scaleY = ks * (pill?.wobY ?: 1f)

        updatePill(root, a, count, rl)

        // teks jumlah adalah isi pil: z-nya mengikuti pil, jadi di keadaan 2 ikut berada di belakang dock notifikasi
        ln.translationZ = pill?.translationZ ?: 0f
    }

    private fun hideLabels(fadePill: Boolean = false) {
        labelCenter?.let { it.alpha = 0f; it.visibility = View.INVISIBLE }
        labelCount?.let { it.alpha = 0f; it.visibility = View.INVISIBLE }
        hidePill(fadePill)
        hideSlider()
    }

    // ---- pil kaca di belakang "N Notifications" ----

    // Geometri pil dalam piksel layar: [left, top, lebar, tinggi]. Pusat pil = pusat teks "N Notifications"
    // (tengah layar, countFrac dari atas); ukurannya mengikuti lebar teks + jarak pillPadH/pillPadV.
    // Ini ukuran pil DIAM (sebelum membesar); dipakai juga sebagai titik asal animasi kartu dan zona sentuh.
    // Lebar boleh sedikit melewati halaman A/B saat pantulan geser halaman (pillMediaT -0.12..1.12).
    private fun pillRect(root: ViewGroup, count: Int): FloatArray {
        val dm = root.resources.displayMetrics
        val d = dm.density
        val ln = labelCount
        val tw = ln?.paint?.measureText(countText(max(count, 1))) ?: (140f * d)
        val th = if (ln != null && ln.height > 0) ln.height.toFloat() else 24f * d
        val countW = tw + 2f * Config.pillPadHDp * d
        val maxW = (dm.widthPixels - 28f * d).coerceAtLeast(countW)
        val mediaW = (Config.pillMediaDp * d).coerceIn(countW, maxW)
        val w = countW + (mediaW - countW) * pillMediaT.coerceIn(-0.12f, 1.12f)
        val h = th + 2f * Config.pillPadVDp * d
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels * Config.countFrac
        return floatArrayOf(cx - w / 2f, cy - h / 2f, w, h)
    }

    // ---- deteksi kartu media player untuk halaman mini di pil ----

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

    // Media player = notifikasi dengan sesi media (android.mediaSession) atau kategori transport.
    // Record layar, notifikasi sistem, dan progres ditolak walau ROM menandainya sebagai media (isMediaRow).
    private fun isMediaCard(row: View): Boolean {
        val sbn = sbnOf(row)
        if (sbn == null) {
            // cadangan kalau data notifikasi tidak terbaca
            return row.javaClass.name.contains("MediaContainer") ||
                findChild(row, 6) {
                    it.javaClass.name.contains("MediaContainer") ||
                        it.javaClass.name.contains("MediaCarousel")
                } != null
        }
        val n = sbn.notification
        val pkg = sbn.packageName.orEmpty()
        // record layar, sistem, dan progres bukan media player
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
        // cadangan: ambil teks terbesar yang terlihat di kartu media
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

    // Pilih ImageView yang paling mirip foto album: hampir persegi, bukan ikon kecil, bukan latar yang hampir
    // seukuran kartu, dan id-nya tidak berbau background/blur/ikon aplikasi. (Dulu dipilih "gambar terbesar",
    // yang bisa jatuh ke gambar latar kartu sehingga foto di pil tidak pernah berubah.)
    private fun bestArtView(row: View): ImageView? {
        val d = row.resources.displayMetrics.density
        val cardArea = max(1, row.width).toFloat() * max(1, row.height).toFloat()
        var best: ImageView? = null
        var bestScore = -1e9f
        fun walk(v: View, depth: Int) {
            if (depth > 9) return
            if (v is ImageView && v.visibility == View.VISIBLE && v.drawable != null && v.width > 0 && v.height > 0) {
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

    // Foto album untuk pil. Sumber utama: largeIcon notifikasi (berubah tiap lagu), cadangan: ImageView foto album
    // di kartu. Hasilnya disalin jadi Bitmap kecil milik kita (tanpa mengubah bounds drawable milik kartu, dan
    // aman dari bitmap hardware / bitmap yang di-recycle sistem). Diambil ulang tiap judul / sumber gambar berubah.
    private fun refreshArt(row: View, now: Long) {
        val sbn = sbnOf(row)
        val li = try { sbn?.notification?.getLargeIcon() } catch (_: Throwable) { null }
        var iv: ImageView? = null
        val key: String
        if (li != null) {
            key = "L" + System.identityHashCode(li) + "|" + mediaTitle
        } else {
            iv = bestArtView(row)
            val dr = iv?.drawable
            val gen = try { (dr as? BitmapDrawable)?.bitmap?.generationId ?: 0 } catch (_: Throwable) { 0 }
            key = "V" + System.identityHashCode(dr) + "|" + gen + "|" + mediaTitle
        }
        if (key == mediaArtKey) return
        if (now - mediaArtFailAt < 1500L) return
        val dr: Drawable? = if (li != null) {
            try { li.loadDrawable(row.context) } catch (_: Throwable) { null }
        } else iv?.drawable
        val bmp = snapshotArt(dr)
        if (bmp != null) {
            mediaArtBmp = bmp
            mediaArtKey = key
        } else {
            mediaArtFailAt = now
        }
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

    // Cari kartu media. Pencarian memakai alive() (bukan isLaidOut) supaya kartu media tetap ketemu walaupun
    // sedang disembunyikan sistem atau sedang dianimasikan, sehingga tidak muncul lagi di daftar.
    private fun refreshMedia(g: ViewGroup): View? {
        // cegah pindai yang memunculkan lagi kartu lain selama mode media saja
        if (soloMedia) {
            val s = soloCardRef?.get() as? View
            if (s != null && alive(s) && isMediaCard(s)) {
                mediaRowRef = WeakReference(s)
                mediaAvailable = true
                return s
            }
        }
        val now = SystemClock.uptimeMillis()
        val cached = mediaRowRef?.get() as? View
        if (cached != null && alive(cached) && isMediaCard(cached) && now - mediaScanAt < 300L) {
            mediaAvailable = true
            return cached
        }
        mediaScanAt = now
        val old = cached
        var row: View? = null
        // pertahankan baris media yang sudah dipilih selama masih valid
        if (old != null && alive(old) && isMediaCard(old)) {
            row = old
        } else {
            // pindai anak stack langsung (tanpa collectCards, supaya kartu yang disembunyikan tidak dimunculkan lagi)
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

    // masuk mode media saja. byTap = true: kartu tumbuh dari pil dengan animasi (soloOpenT 0 -> 1);
    // byTap = false: dibuka lewat swipe naik, kemajuannya mengikuti jari (soloOpenT langsung 1).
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

    // buka hanya kartu media player, dengan animasi tumbuh dari pil (pegas: sedikit memantul di ujung)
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

    // Blur pil memakai blur notifikasi XOS yang sudah ada: DepthUtil.enableEffectRowBlur memasang render effect
    // cross-window blur pada view, mekanisme yang sama dengan latar kartu notifikasi (TrNotificationBackgroundView).
    // View harus sudah menempel di window. Kalau tidak tersedia, pakai drawable blur platform, lalu tint biasa.
    private fun ensurePillBlur(pv: PillView) {
        if (!pv.isAttachedToWindow || pillXosBlur?.get() === pv) return
        // beri waktu window selesai terpasang (mis. setelah ganti wallpaper / tema) sebelum memasang blur lintas-window
        if (SystemClock.uptimeMillis() - pillCreatedAt < 700L) return

        // 1) blur notifikasi XOS (DepthUtil + TranView)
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
                pv.useFallback = true   // tint pil tetap digambar di atas blur
                log("pil: blur notifikasi XOS aktif (DepthUtil.enableEffectRowBlur)")
            } catch (t: Throwable) {
                once("pillXosFail") { log("pil: blur notifikasi XOS gagal: $t") }
            }
            if (pillXosBlur?.get() === pv) return
        }

        // 2) cadangan: drawable blur belakang-window platform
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

    // Pil terlihat bersama teks "N Notifications" (atau mini media). Saat masuk keadaan 2, pil TIDAK berubah
    // jadi bentuk kartu: pil hanya membesar sedikit dari ukuran aslinya (pillGrowScale) dan bergeser ke atas
    // sedikit (pillRiseDp), lalu langsung memudar. Pil dan isinya berada di belakang kartu.
    // Alpha lewat radius blur + alpha tint (bukan View.alpha saja, karena View.alpha tidak ikut memudarkan blur
    // belakang-window).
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

        // pembesaran kecil dari ukuran asli: gt 0 = ukuran pil diam, 1 = (1 + pillGrowScale) kali ukuran asli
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
        // posisi memakai ukuran view yang sedang terpasang (ukuran baru baru terpasang di frame berikutnya),
        // jadi pusat pil tidak goyang saat membesar. Pusat pil tetap, lalu digeser naik sebesar rise.
        val curW = if (pv.width > 4) pv.width.toFloat() else fw
        val curH = if (pv.height > 4) pv.height.toFloat() else fh
        pv.translationX = pr[0] + pr[2] / 2f - curW / 2f - rl[0]
        pv.translationY = pr[1] + pr[3] / 2f - curH / 2f - rl[1] - rise
        if (pv.visibility != View.VISIBLE) {
            if (a < 0.02f) pv.showBouncy() else pv.showNow()
        } else if (a > 0.02f) {
            // pengguna sudah mulai menggeser: hentikan grow-in, skala diatur animasi masuk keadaan 2
            pv.stopGrow()
        }
        // ikut memudar/muncul saat pil masuk/keluar dari belakang kartu (jangan ganggu grow-in di keadaan 1)
        if (a > 0.02f) pv.alpha = pa

        // masuk keadaan 2: pil pindah ke belakang kartu. Skala selalu 1 (membesarnya lewat ukuran, bukan skala,
        // supaya sudut tetap bulat)
        // v0.56: menutup dan pil sudah cukup terlihat: beri goyang pegas cair (lihat PillView.wobble)
        if (pillWobPending && a <= Config.pillBounceAt && animator?.isRunning == true) {
            pillWobPending = false
            pv.wobble(Config.pillBounce, Config.pillBounceHz, Config.pillBounceDamp)
        }
        if (a > 0.001f) {
            if (a > 0.02f) {
                // skala dasar 1; hanya goyang cair (kalau sedang berjalan) yang boleh mengubahnya
                pv.restScale()
            }
            pv.translationZ = -1f
        } else {
            pv.translationZ = 0f
        }

        val baseR = if (Config.pillRadiusDp >= 0f) Config.pillRadiusDp * d else pr[3] / 2f
        val radius = (baseR * k).coerceIn(0f, min(fw, fh) / 2f)
        val blurR = (Config.pillBlurPx * pa).toInt()
        val tintA = (Config.pillTintA * pa).toInt().coerceIn(0, 255)
        pv.setMedia(pillMediaT, mediaTitle, mediaText, mediaArtBmp)
        // isi mini media tetap berukuran pil diam, di tengah pil yang membesar sedikit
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
        // bentuk (outline) pil selalu diperbarui; tint hanya digambar kalau bukan blur drawable platform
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

    // pil: latar dari drawable blur platform (dipasang sebagai background) atau render effect XOS.
    // onDraw menggambar tint kaca, border, dan halaman mini media player di atas blur.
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
        private var mediaT = 0f
        private var mediaTitle = ""
        private var mediaText = ""
        private var mediaArt: Bitmap? = null
        private var marqueeT0 = 0L
        private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // ukuran isi (mini media) = ukuran pil diam; isi dipusatkan di dalam pil yang membesar sedikit
        private var contentW = 0f
        private var contentH = 0f
        private var shown = false
        private var hiding = false
        private var growAnim: ValueAnimator? = null
        var useFallback = true
        private var radius = 0f
        private var fillA = 0

        init {
            // blur notifikasi XOS digambar di belakang view, jadi potong mengikuti bentuk pil
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = radius.coerceIn(0f, min(view.width, view.height) / 2f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            clipToOutline = true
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

        // hentikan animasi grow-in (pengguna mulai menggeser)
        fun stopGrow() {
            growAnim?.cancel()
            growAnim = null
            animate().cancel()
        }

        // v0.56: goyang cair saat pil kembali muncul (menutup): lebar dan tinggi bergantian menyempit-melebar dengan
        // arah berlawanan (volume terasa tetap), tinggi sedikit tertinggal dari lebar, teredam eksponensial.
        // Mulai dari 0 (tanpa lompatan). Dipisah dari stopGrow karena stopGrow dipanggil tiap frame oleh updatePill.
        var wobX = 1f
            private set
        var wobY = 1f
            private set
        private var wobAnim: ValueAnimator? = null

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
                scaleX = wobX
                scaleY = wobY
            }
            an.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (wobAnim === animation) wobAnim = null
                    wobX = 1f
                    wobY = 1f
                    scaleX = 1f
                    scaleY = 1f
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
        }

        // skala dasar pil = 1, kecuali sedang goyang cair
        fun restScale() {
            scaleX = wobX
            scaleY = wobY
        }

        // muncul dengan grow-in yang benar-benar memantul (overshoot): membesar sedikit melewati ukuran asli
        // lalu menetap. Alpha dianimasikan terpisah (tidak ikut overshoot).
        fun showBouncy() {
            if (shown && visibility == View.VISIBLE) return
            shown = true
            hiding = false
            stopGrow()
            cancelWobble()
            alpha = 0f
            scaleX = 0.55f
            scaleY = 0.55f
            visibility = View.VISIBLE
            val an = ValueAnimator.ofFloat(0f, 1f)
            an.duration = (520f * Config.animScale).toLong()
            val ov = OvershootInterpolator(2.2f)
            an.addUpdateListener {
                val f = it.animatedFraction
                val s = 0.55f + 0.45f * ov.getInterpolation(f)
                scaleX = s
                scaleY = s
                alpha = (f * 3f).coerceAtMost(1f)
            }
            growAnim = an
            an.start()
        }

        fun showNow() {
            stopGrow()
            shown = true
            hiding = false
            alpha = 1f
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
                        scaleX = 1f
                        scaleY = 1f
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
            scaleX = 1f
            scaleY = 1f
            // tidak perlu memutus jadwal gambar ulang: onDraw berhenti menjadwalkan
            // sendiri begitu mediaT = 0 atau visibility bukan VISIBLE
        }

        // onDraw tidak boleh melempar exception (di System UI itu = crash): semua dibungkus
        override fun onDraw(canvas: Canvas) {
            val sc = canvas.save()
            try {
                drawAll(canvas)
            } catch (_: Throwable) {
            } finally {
                try { canvas.restoreToCount(sc) } catch (_: Throwable) { }
            }
            // satu-satunya sumber animasi (equalizer + marquee): hanya selagi halaman media tampil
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

        // halaman mini media player: art + judul/artis + equalizer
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
            // judul/artis yang tidak muat: tahan sebentar, lalu bergeser sampai ujungnya terbaca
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

        // border kaca: tepi atas terang memudar ke bawah + kilau tipis di dalam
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

        private fun cut(s: String, p: Paint, w: Float): String {
            if (s.isEmpty() || p.measureText(s) <= w) return s
            var lo = 0
            var hi = s.length
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (p.measureText(s.substring(0, mid) + "…") <= w) lo = mid else hi = mid - 1
            }
            return if (lo <= 0) "…" else s.substring(0, lo) + "…"
        }
    }

    // ---- slider scroll (tepi kanan, keadaan 3) ----

    // hanya bagian putih (thumb); trek abu-abu dihilangkan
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

    // sembunyikan seketika (keluar dari keadaan 3, layar mati, dll)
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

    // fade in / fade out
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

    // dipicu saat daftar bergerak: tampil, lalu hilang lagi setelah sliderHideMs tanpa gerakan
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

    // seret slider: posisi jari menentukan posisi gulir daftar
    private fun dragSlider(y: Float) {
        val range = (sliderTrackH - sliderThumbH).coerceAtLeast(1f)
        val frac = ((y - sliderTrackTop - sliderThumbH / 2f) / range).coerceIn(0f, 1f)
        scrollY = frac * scrollMaxPx
        sliderPoke = true
        applyState()
    }

    // ---- fade atas daftar (mask) ----

    // Hook dispatchDraw milik view stack: kartu digambar di layer terpisah, lalu bagian di atas garis dihapus
    // (DST_OUT) dan bagian tepat di bawah garis dibuat memudar setebal topFadeDp, jadi potongan atas tidak datar.
    // Kalau class stack tidak punya dispatchDraw sendiri, potongan atas tetap datar (clipBounds saja).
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
                        // mask hanya boleh digambar saat keyguard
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
                        // di atas garis: dihapus penuh
                        canvas.drawRect(l, t, r, line, maskSolid)
                        // di bawah garis: memudar dari transparan ke utuh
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

    // matikan fade atas daftar. Dipanggil setiap keluar dari keyguard supaya notifikasi di home screen tidak ikut terpotong.
    private fun clearMask(sv: View?) {
        if (!maskOn && maskStrength == 0f && maskFade == 0f) return
        maskOn = false
        maskStrength = 0f
        maskFade = 0f
        sv?.invalidate()
    }

    // on = ada kartu yang ter-scroll melewati garis atas. Kekuatan fade naik bertahap seiring jarak gulir.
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

    // Jam yang ditemukan di root (dipakai untuk meletakkan overlay gelap tepat di bawahnya)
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

    // Host yang tidak aman untuk disisipi view tambahan
    private fun unsafeHost(g: ViewGroup): Boolean {
        val n = g.javaClass.name
        return g is android.widget.AdapterView<*> || g is android.widget.ScrollView ||
            n.contains("RecyclerView") || n.contains("ViewPager") || n.contains("MotionLayout")
    }

    // Overlay gelap untuk wallpaper di keadaan 3. Diletakkan TEPAT DI BAWAH jam, supaya jam tidak ikut gelap.
    // Kalau jam tidak ditemukan di root yang sama (atau induknya tidak aman), overlay di paling bawah root.
    // Overlay hanya dipasang saat benar-benar dibutuhkan dan dilepas lagi saat tidak (lihat updateDim), supaya
    // hierarki view sistem tidak disentuh waktu masuk lockscreen / ganti wallpaper.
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
        // dim baru mulai di q = 0.1 (bukan 0): pantulan kecil di keadaan 2 tidak boleh memasang / melepas overlay
        // di dekat jam. Tetap mencapai dimAlpha penuh di q = 1.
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

    // sembunyikan dan lepas dari hierarki (tidak ada view tambahan kita di dekat jam saat dim tidak dipakai)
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
        stackOpen = false
        stackLocked = false
        hideDim()
        hideLabels()
        restoreClip()
        // kartu media yang kita sembunyikan dari notification center dikembalikan; sistem yang mengatur lagi sesudahnya
        hiddenMediaRef?.get()?.let { if (it.visibility == View.INVISIBLE) it.visibility = View.VISIBLE }
        hiddenMediaRef = null
        for (c in morphs.keys.toList()) clearMorph(c)
        for (c in fadeState.keys.toList()) {
            val st = fadeState[c] ?: continue
            restoreFade(c, st)
        }
        // kembalikan SEMUA kartu yang pernah kita ubah, bukan hanya anak stack yang sedang dipegang: kalau stack
        // yang dipegang berbeda dari yang tadi ditata, kartu sisa tertinggal bergeser ke kiri di home screen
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

    // Tiap window baru dipindai beberapa kali (isi menu bisa baru terpasang setelah addView).
    // Kalau berisi teks "Power Off" dan "Restart", tombol Reset UI ditempel di bawah deretan tombol.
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

    // kata label "power off" dan "restart" (huruf kecil), termasuk terjemahan dari resource sistem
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

    // cari view bulat (ikon tombol) di dalam satu item, untuk meniru ukurannya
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

        // satu item (ikon + teks) = induk terdekat label yang lebih tinggi dari label dan bukan selebar layar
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

        // ikuti label Restart tiap frame (posisi, fade-in, animasi masuk menu)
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

    // letakkan tombol: rata tengah layar, tepat di bawah label Restart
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

    // Reset System UI: jalur utama lewat root (broadcast ke aplikasi modul, yang menjalankan su -c killall).
    // Cadangan: kalau root tidak ada / ditolak, System UI mematikan dirinya sendiri dan langsung dibangkitkan
    // lagi oleh sistem (proses persistent).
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

    // ikon tombol: lingkaran kaca + bingkai layar dengan panah putar di dalamnya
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

            // bingkai "layar"
            val half = r * 0.52f
            box.set(cx - half, cy - half, cx + half, cy + half)
            canvas.drawRoundRect(box, r * 0.16f, r * 0.16f, ink)

            // panah putar di dalam bingkai (busur 290 derajat, ujungnya di 230 derajat)
            val ar = half * 0.52f
            box.set(cx - ar, cy - ar, cx + ar, cy + ar)
            canvas.drawArc(box, -60f, 290f, false, ink)
            val th = Math.toRadians(230.0)
            val ex = cx + ar * cos(th).toFloat()
            val ey = cy + ar * sin(th).toFloat()
            val tx = (-sin(th)).toFloat()   // arah gerak (searah jarum jam)
            val ty = cos(th).toFloat()
            val nx = cos(th).toFloat()      // arah keluar dari pusat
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
