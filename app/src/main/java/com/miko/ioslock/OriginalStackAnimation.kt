package com.miko.ioslock

import kotlin.math.min

// Semua konstanta visual gaya Original ada di file ini, supaya bisa dituning langsung dari sini
// tanpa menyentuh file lain (StackAnimCore, MainHook, atau gaya lain).
private const val DOCK2_PEEK_DP = 17f

/**
 * Original - daftar notifikasi biasa (tanpa tumpukan gaya iOS).
 *
 * Semua tata letak dan animasi kartu untuk gaya Original ada di file ini.
 *
 * - keadaan 2: beberapa kartu penuh dengan jarak, sisanya menumpuk sedikit di belakang
 *   kartu penuh terakhir.
 * - keadaan 3: daftar penuh dengan jarak kecil, mengalir ke bawah.
 */
object OriginalStackAnimation : StackAnimation {

    override val backStyle = StackBackStyle.STACK

    override val labelPlacement = StackLabelPlacement.ABOVE

    override fun labelFade(q: Float): Float = 1f

    override fun state2(m: StackMetrics): StackLayout = dockLayout(m)

    override fun state3(m: StackMetrics): StackLayout = plainList(m.hs, m.listTop, m.gap3)

    override fun compose(c: StackCompose) {
        val n = c.outBottom.size
        if (n == 0) return
        val lag = c.stagger.coerceIn(0f, 0.8f)
        val m = n - 1

        // progres kartu ke-2 dan ke-3 (0 = posisi keadaan 2, 1 = posisi keadaan 3)
        val e = FloatArray(n)
        for (i in 1 until min(n, 3)) {
            val start = if (m > 1) lag * (i - 1) / (m - 1) else 0f
            e[i] = smoothStep(((c.q - start) / (1f - lag)).coerceIn(0f, 1f))
        }

        var prev = c.la.bottom[0] + (c.lb.bottom[0] - c.la.bottom[0]) * c.q
        c.outBottom[0] = prev
        c.outScale[0] = 1f + (c.lb.scale[0] - 1f) * c.q
        for (i in 1 until n) {
            val dA = c.la.bottom[i] - c.la.bottom[i - 1]
            val dB = c.lb.bottom[i] - c.lb.bottom[i - 1]
            val travel = c.la.bottom[i] - c.lb.bottom[i]
            // jarak tepi bawah kartu depan ke tepi bawah kartu ini kalau jaraknya tepat gap keadaan 2
            val reach = c.hs[i] * c.la.scale[i] + c.gapA
            val grow = dB - reach
            val s: Float
            if (i <= 2) {
                // kartu 2 dan 3: berurutan, mengikuti kartu di depannya
                val cap = if (c.la.bottom[i] > c.lb.bottom[i]) c.la.bottom[i] else c.lb.bottom[i]
                prev = min(prev + dA + (dB - dA) * e[i], cap)
                s = e[i]
            } else if (travel > 0.5f && dB >= c.hs[i] * c.lb.scale[i] && travel + grow > 1f) {
                // kartu ke-4 dst. MENUNGGU di posisi keadaan 2 sampai tepi bawah kartu di depannya naik
                // ke batas (satu gap default di atas tepi atas kartu ini), lalu ikut bergerak
                prev = min(c.la.bottom[i], (travel * (prev + reach) + grow * c.la.bottom[i]) / (travel + grow))
                s = ((c.la.bottom[i] - prev) / travel).coerceIn(0f, 1f)
            } else {
                // kartu yang tujuannya tetap di tumpukan bawah: hanya bergeser sedikit mengikuti jari
                prev = c.la.bottom[i] - travel * c.q
                s = c.q
            }
            c.outBottom[i] = prev
            c.outScale[i] = c.la.scale[i] + (c.lb.scale[i] - c.la.scale[i]) * s
        }

        for (i in 0 until n) {
            c.outFinal[i] = c.outBottom[i]
            c.outOpen[i] = 1f
        }
        if (c.a < 1f) {
            for (i in 0 until n) {
                val aI = if (i == 0) (c.a * c.firstSpeed).coerceAtMost(1f) else c.a
                val ea = openProgress(i, n, aI, c.openStagger)
                c.outOpen[i] = ea
                c.outBottom[i] = c.origin + (c.outBottom[i] - c.origin) * ea
            }
        }
    }

    // keadaan 2 gaya dock: 'full' kartu depan tampil penuh dengan jarak gap (boleh sedikit menumpuk),
    // kartu sisanya ditumpuk di belakang kartu penuh terakhir
    private fun dockLayout(m: StackMetrics): StackLayout {
        val n = m.hs.size
        val out = StackLayout(n)
        val k = min(Config.full2.coerceAtLeast(1), n)

        var sumH = 0f
        for (i in 0 until k) sumH += m.hs[i]
        val avail = m.limit2 - (if (n > k) m.minPeek else 0f) - m.top2
        val g = if (k > 1) ((avail - sumH) / (k - 1)).coerceIn(-m.overlapMax, m.gap2) else m.gap2

        var y = m.top2
        for (i in 0 until k) {
            y += m.hs[i]
            out.bottom[i] = y
            out.scale[i] = if (i == k - 1 && n > k) m.frontScale else 1f
            out.kind[i] = 0
            y += g
        }
        val base = out.bottom[k - 1]
        val maxPeek = DOCK2_PEEK_DP * m.density
        val peek = (m.limit2 - base).coerceIn(m.minPeek, if (maxPeek > m.minPeek) maxPeek else m.minPeek)
        // kartu belakang: mengintip sedikit ke bawah, berapa pun jumlah kartunya
        for (i in k until n) {
            val j = i - k
            val f = when {
                i == n - 1 -> 1f
                j == 0 -> 0.88f
                j == 1 -> 0.98f
                else -> 1f
            }
            out.bottom[i] = base + peek * f
            out.scale[i] = 1f - m.scaleStep * min(j + 1, 3)
            out.kind[i] = 1
        }
        clampToLine(out, m.limit2)
        return out
    }
}
