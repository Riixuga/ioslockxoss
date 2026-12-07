package com.miko.ioslock

import kotlin.math.min

/**
 * Stack 1 - gaya iOS 26 (3 keadaan).
 *
 * Semua tata letak dan animasi kartu notifikasi untuk Stack 1 ada di file ini, jadi bisa diubah
 * tanpa menyentuh MainHook atau gaya lain.
 *
 * - keadaan 2: kartu 1 duduk di posisi kartu ke-3, kartu sisanya rata persis di belakangnya
 *   (tidak terlihat, muncul satu per satu saat kartu di depannya naik).
 * - keadaan 3: daftar penuh dengan jarak kecil, mengalir ke bawah dari garis atas daftar.
 * - garis merah (StackMetrics.limit2 / limit3): tidak ada kartu yang turun melewatinya.
 */
object Stack1Animation : StackAnimation {

    /**
     * Seberapa jauh animasi opening kartu 1 berjalan (0..1) sebelum kartu 2 dan seterusnya
     * mulai "grow in". Naikkan untuk jeda lebih lama, turunkan agar lebih serempak.
     */
    private const val GROW_DELAY = 0.35f

    override val backStyle = StackBackStyle.FLAT

    override val labelPlacement = StackLabelPlacement.ABOVE

    override fun labelFade(q: Float): Float = ((q - 0.04f) / 0.26f).coerceIn(0f, 1f)

    override fun state2(m: StackMetrics): StackLayout {
        val n = m.hs.size
        val dock = dockLayout(m)
        val out = StackLayout(n)

        // kartu 1 duduk di posisi kartu ke-3 pada tata letak tiga kartu, supaya posisinya tidak
        // berubah walau jumlah notifikasi berkurang (kartu yang tidak ada dianggap setinggi
        // kartu terakhir)
        val base = if (n >= 3) {
            dock.bottom[2]
        } else {
            val hRef = m.hs[n - 1]
            var y = m.top2
            for (i in 0 until 3) {
                y += if (i < n) m.hs[i] else hRef
                if (i < 2) y += m.gap2
            }
            val maxBase = maxOfLine(m.limit2 - (if (n > 1) m.minPeek else 0f), m.top2 + m.hs[0])
            min(y, maxBase)
        }
        out.bottom[0] = base
        out.scale[0] = 1f
        out.kind[0] = 0
        // iOS 26: kartu belakang rata persis di balik kartu depan, baru terlihat saat memisah
        for (i in 1 until n) {
            out.bottom[i] = base
            out.scale[i] = 1f
            out.kind[i] = 1
        }
        clampToLine(out, m.limit2)
        return out
    }

    override fun state3(m: StackMetrics): StackLayout = plainList(m.hs, m.listTop, m.gap3)

    // kartu 2 dan seterusnya bergerak bersama: begitu kartu 1 mulai naik, SEMUA kartu sesudahnya
    // langsung "grow in" dari balik kartu 1 dengan cara yang sama (tanpa menunggu kartu di
    // depannya naik dulu, tanpa jeda bertingkat)
    override fun compose(c: StackCompose) {
        val n = c.outBottom.size
        if (n == 0) return

        var prev = c.la.bottom[0] + (c.lb.bottom[0] - c.la.bottom[0]) * c.q
        c.outBottom[0] = prev
        c.outScale[0] = 1f + (c.lb.scale[0] - 1f) * c.q

        for (i in 1 until n) {
            val aI = c.la.bottom[i]
            val bI = c.lb.bottom[i]
            // kartu belakang langsung tumbuh sejak awal, sama seperti kartu ke-5 dan seterusnya
            val u = smoothStep(c.q)
            prev = aI + (bI - aI) * u
            c.outBottom[i] = prev
            c.outScale[i] = c.la.scale[i] + (c.lb.scale[i] - c.la.scale[i]) * u
        }

        for (i in 0 until n) {
            c.outFinal[i] = c.outBottom[i]
            c.outOpen[i] = 1f
        }

        // ANIMASI OPENING (c.a: 0 -> 1)
        // Sama untuk semua kartu: kartu 1 naik dari origin lebih dulu, lalu kartu 2 dan
        // seterusnya (kartu 2, 3, 4, 5, ...) tumbuh keluar dari balik kartu 1 bersamaan.
        // Tidak ada lagi gerak bertingkat dari origin per kartu (openStagger) untuk kartu 2+.
        if (c.a < 1f) {
            // kartu 1: naik dari origin ke posisinya
            val a0 = (c.a * c.firstSpeed).coerceAtMost(1f)
            val e0 = openProgress(0, n, a0, c.openStagger)
            val b0 = c.origin + (c.outFinal[0] - c.origin) * e0
            c.outOpen[0] = e0
            c.outBottom[0] = b0

            // kartu 2+: menempel di balik kartu 1, lalu tumbuh ke posisi akhir
            // setelah kartu 1 naik (GROW_DELAY), semuanya dengan progres yang sama
            val g = smoothStep(((c.a - GROW_DELAY) / (1f - GROW_DELAY)).coerceIn(0f, 1f))
            val fin0 = c.outFinal[0]
            for (i in 1 until n) {
                c.outBottom[i] = b0 + (c.outFinal[i] - fin0) * g
                c.outOpen[i] = g
            }
        }
    }

    // tata letak tiga kartu penuh (dipakai untuk mencari posisi kartu 1)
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

    private fun maxOfLine(a: Float, b: Float): Float = if (a > b) a else b
}
