package com.miko.ioslock

import kotlin.math.min

// Semua konstanta visual gaya Stack 2 ada di file ini, supaya bisa dituning langsung dari sini
// tanpa menyentuh file lain (StackAnimCore, MainHook, atau gaya lain).
private const val IOS18_PEEK_DP = 7f
private const val IOS18_SCALE_STEP = 0.045f
private const val IOS18_LABEL_PAD_DP = 6f

/**
 * Stack 2 - gaya iOS 18 (4 keadaan).
 *
 * Semua tata letak dan animasi kartu notifikasi untuk Stack 2 ada di file ini.
 *
 * - keadaan 2: kartu 1 duduk di posisi kartu ke-3, kartu berikutnya hanya terlihat sebagai
 *   tepi tipis yang mengintip di bawahnya.
 * - keadaan 3: daftar penuh. Jarak kartu 1 ke kartu 2 SAMA dengan jarak kartu lainnya.
 * - garis merah (StackMetrics.limit2 / limit3): tidak ada kartu yang turun melewatinya.
 */
object Stack2Animation : StackAnimation {

    override val backStyle = StackBackStyle.EDGE

    override val labelPlacement = StackLabelPlacement.ABOVE

    override val labelPadDp = IOS18_LABEL_PAD_DP

    override fun labelFade(q: Float): Float = ((q - 0.08f) / 0.30f).coerceIn(0f, 1f)

    override fun state2(m: StackMetrics): StackLayout {
        val n = m.hs.size
        val dock = dockLayout(m)
        val out = StackLayout(n)

        // sama seperti Stack 1: kartu 1 duduk di posisi kartu ke-3 agar tidak melompat saat
        // jumlah notifikasi berubah
        val base = if (n >= 3) {
            dock.bottom[2]
        } else {
            val hRef = m.hs[n - 1]
            var y = m.top2
            for (i in 0 until 3) {
                y += if (i < n) m.hs[i] else hRef
                if (i < 2) y += m.gap2
            }
            val maxBase = if (m.limit2 - (if (n > 1) m.minPeek else 0f) > m.top2 + m.hs[0]) {
                m.limit2 - (if (n > 1) m.minPeek else 0f)
            } else {
                m.top2 + m.hs[0]
            }
            min(y, maxBase)
        }
        out.bottom[0] = base
        out.scale[0] = 1f
        out.kind[0] = 0
        // iOS 18: tepi tumpukan terselip di bawah kartu depan, hanya 2 tepi tipis yang terlihat
        for (i in 1 until n) {
            val j = min(i, 2)
            out.bottom[i] = base + IOS18_PEEK_DP * m.density * j
            out.scale[i] = 1f - IOS18_SCALE_STEP * j
            out.kind[i] = 1
        }
        clampToLine(out, m.limit2)
        return out
    }

    // jarak antar kartu sama rata: tidak ada ruang tambahan sesudah kartu 1
    override fun state3(m: StackMetrics): StackLayout = plainList(m.hs, m.listTop, m.gap3)

    override fun compose(c: StackCompose) {
        val n = c.outBottom.size
        if (n == 0) return

        var prev = c.la.bottom[0] + (c.lb.bottom[0] - c.la.bottom[0]) * c.q
        c.outBottom[0] = prev
        c.outScale[0] = 1f + (c.lb.scale[0] - 1f) * c.q

        var drive = c.q
        var back = 0
        for (i in 1 until n) {
            val aI = c.la.bottom[i]
            val bI = c.lb.bottom[i]
            val travel = aI - bI
            val reach = c.hs[i] * c.la.scale[i] * CHAIN_CLEAR + c.gapA
            val dB = bI - c.lb.bottom[i - 1]
            val grow = dB - reach
            val u: Float
            if (travel > 0.5f && dB >= c.hs[i] * c.lb.scale[i] && travel + grow > 1f) {
                // menunggu sampai kartu di depannya naik dan ada gap, lalu ikut naik dan membesar
                prev = min(aI, (travel * (prev + reach) + grow * aI) / (travel + grow))
                u = ((aI - prev) / travel).coerceIn(0f, 1.1f)
                drive = u
                back = 0
            } else {
                // tumpukan belakang: tetap kecil di belakang, baru membuka mengikuti kartu terakhir
                val st = min(CHAIN_BACK_STAGGER * back, 0.6f)
                back++
                val t = ((drive - st) / (1f - st)).coerceIn(0f, 1.1f)
                u = if (t <= 1f) smoothStep(t) else t
                prev = aI + (bI - aI) * u
            }
            c.outBottom[i] = prev
            c.outScale[i] = c.la.scale[i] + (c.lb.scale[i] - c.la.scale[i]) * u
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

    private fun dockLayout(m: StackMetrics): StackLayout {
        val n = m.hs.size
        var full = min(Config.full2.coerceAtLeast(1), n)
        while (full > 1 && !dockFits(m.hs, m.top2, full, m.limit2, m.minPeek, m.overlapMax)) full--
        val out = StackLayout(n)
        var y = m.top2
        for (i in 0 until full) {
            y += m.hs[i]
            out.bottom[i] = y
            out.scale[i] = 1f
            out.kind[i] = 0
            y += m.gap2
        }
        val rest = n - full
        if (rest > 0) {
            val base = out.bottom[full - 1]
            val room = (m.limit2 - base).coerceAtLeast(m.minPeek * rest)
            val peek = (room / rest).coerceIn(m.minPeek, m.minPeek * 2.4f)
            for (j in 0 until rest) {
                val i = full + j
                out.bottom[i] = (base + peek * (j + 1)).coerceAtMost(m.limit2)
                out.scale[i] = (1f - m.scaleStep * (j + 1) * 1.4f).coerceAtLeast(0.80f)
                out.kind[i] = 1
            }
        }
        clampToLine(out, m.limit2)
        return out
    }
}
