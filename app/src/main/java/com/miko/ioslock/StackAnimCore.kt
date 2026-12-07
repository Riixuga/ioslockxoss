package com.miko.ioslock

import kotlin.math.min

// v0.69: tata letak dan animasi kartu notifikasi dipisah per gaya (lihat Stack1Animation.kt,
// Stack2Animation.kt, OriginalStackAnimation.kt) supaya bisa diubah per file .kt tanpa
// menyentuh MainHook. File ini hanya berisi tipe data dan bantuan yang dipakai bersama.

// jarak maksimum (dp) tumpukan belakang mengintip di bawah kartu penuh terakhir (gaya Original)
internal const val DOCK2_PEEK_DP = 17f

// gaya Stack 2 (iOS 18): tebal tiap tepi tumpukan, pengecilannya, dan jarak judul ke kartu
internal const val IOS18_PEEK_DP = 7f
internal const val IOS18_SCALE_STEP = 0.045f
internal const val IOS18_LABEL_PAD_DP = 6f

// gaya Stack 1: kartu lama mengintip ke bawah di balik kartu depan seperti dek kartu,
// berapa level yang terlihat, dan pengecilan tiap level
internal const val STACK1_PEEK_DP = 18f
internal const val STACK1_PEEK_MAX = 3
internal const val STACK1_PEEK_SCALE = 0.03f
// jarak (dp) antar kartu saat kartu belakang mulai terlihat (dipakai MainHook)
internal const val STACK_SEP_FADE_DP = 18f

// Stack 1 & 2: 1f = kartu mulai bergerak setelah ada gap penuh (persis kartu 4-5 dulu).
// Kalau kartu belakang terasa telat membuka, turunkan ke 0.7f
internal const val CHAIN_CLEAR = 1f
// jeda antar kartu tumpukan belakang saat membuka (0 = serentak)
internal const val CHAIN_BACK_STAGGER = 0.10f

// posisi kartu hasil satu perhitungan tata letak
class StackLayout(n: Int) {
    val bottom = FloatArray(n)
    val scale = FloatArray(n)
    val kind = IntArray(n)
}

// bagaimana kartu di belakang kartu depan digambar (dipakai MainHook saat menggambar)
// STACK = bertingkat mengintip (Original), EDGE = tepi tipis mengintip (Stack 2/iOS 18),
// FLAT = rata persis di belakang kartu depan, tersembunyi (Stack 1/iOS 26)
enum class StackBackStyle { STACK, EDGE, FLAT }

// letak judul "Notification Center": di atas kartu 1 atau di bawah kartu 1
enum class StackLabelPlacement { ABOVE, BELOW }

// masukan satu perhitungan tata letak (semua ukuran dalam piksel)
class StackMetrics(
    val hs: FloatArray,      // tinggi kartu yang terlihat
    val top2: Float,         // tepi atas kartu 1 keadaan 2
    val gap2: Float,         // jarak kartu keadaan 2
    val listTop: Float,      // tepi atas daftar keadaan 3
    val gap3: Float,         // jarak kartu keadaan 3
    val limit2: Float,       // garis merah keadaan 2 (batas bawah kartu)
    val limit3: Float,       // garis merah keadaan 3 (batas bawah daftar)
    val minPeek: Float,
    val scaleStep: Float,
    val overlapMax: Float,
    val frontScale: Float,
    val density: Float
)

// masukan animasi keadaan 2 -> 3
class StackCompose(
    val la: StackLayout,
    val lb: StackLayout,
    val a: Float,
    val q: Float,
    val stagger: Float,
    val openStagger: Float,
    val origin: Float,
    val firstSpeed: Float,
    val hs: FloatArray,
    val gapA: Float,
    val limit: Float,
    val outBottom: FloatArray,
    val outScale: FloatArray,
    val outOpen: FloatArray,
    val outFinal: FloatArray
)

interface StackAnimation {
    val backStyle: StackBackStyle
    val labelPlacement: StackLabelPlacement

    /** tata letak keadaan 2 (dock tertutup, kartu masih menumpuk) */
    fun state2(m: StackMetrics): StackLayout

    /** tata letak keadaan 3 (daftar penuh sebelum digulir) */
    fun state3(m: StackMetrics): StackLayout

    /** gerak kartu dari keadaan 2 ke keadaan 3 */
    fun compose(c: StackCompose)

    /** kapan judul "Notification Center" mulai muncul pada tahap 2 -> 3 */
    fun labelFade(q: Float): Float
}

// ---- bantuan umum ----

internal fun smoothStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x + (x * x * (3f - 2f * x) - x) * 0.5f
}

internal fun openProgress(i: Int, n: Int, a: Float, lag: Float): Float {
    val l = if (n > 1) lag.coerceIn(0f, 0.8f) else 0f
    val start = if (n > 1) l * i / (n - 1) else 0f
    val t = ((a - start) / (1f - l)).coerceIn(0f, 1f)
    return smoothStep(t)
}

// daftar kartu datar dari atas (keadaan 3)
internal fun plainList(hs: FloatArray, top: Float, gap: Float): StackLayout {
    val n = hs.size
    val out = StackLayout(n)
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

// apakah 'full' kartu depan masih muat di atas garis merah, dengan sisa ruang untuk tumpukan belakang
internal fun dockFits(
    hs: FloatArray, top: Float, full: Int, limit: Float, minPeek: Float, overlapMax: Float
): Boolean {
    val n = hs.size
    val k = full.coerceIn(1, n)
    var sum = 0f
    for (i in 0 until k) sum += hs[i]
    val avail = limit - (if (n > k) minPeek else 0f) - top
    return if (k > 1) (avail - sum) / (k - 1) >= -overlapMax else sum <= avail
}

// garis merah: tidak ada kartu yang boleh turun melewati batas bawah, pada keadaan apa pun
internal fun clampToLine(l: StackLayout, limit: Float) {
    for (i in l.bottom.indices) if (l.bottom[i] > limit) l.bottom[i] = limit
}

// pilih animasi sesuai gaya tumpukan yang aktif
internal fun stackAnimationFor(dockStack: Boolean, fourState: Boolean): StackAnimation =
    when {
        !dockStack -> OriginalStackAnimation
        fourState -> Stack2Animation
        else -> Stack1Animation
    }
