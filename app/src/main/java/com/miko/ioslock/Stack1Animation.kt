package com.miko.ioslock

import kotlin.math.min

// Semua konstanta visual gaya Stack 1 ada di file ini, supaya bisa dituning langsung dari sini
// tanpa menyentuh file lain (StackAnimCore, MainHook, atau gaya lain).
private const val STACK1_PEEK_DP = 18f
private const val STACK1_PEEK_MAX = 3
private const val STACK1_PEEK_SCALE = 0.03f

/**
 * Stack 1 - gaya iOS 26 (3 keadaan).
 *
 * Semua tata letak dan animasi kartu notifikasi untuk Stack 1 ada di file ini, jadi bisa diubah
 * tanpa menyentuh MainHook atau gaya lain.
 *
 * - keadaan 2: kartu 1 duduk di posisi kartu ke-3, kartu lama mengintip ke bawah di baliknya
 *   seperti dek kartu (tiap kartu lebih rendah dan lebih kecil), jadi tumpukan sudah terlihat
 *   sebelum dibuka. Kartu depan naik secukupnya supaya kartu paling belakang tetap di garis merah.
 * - keadaan 3: daftar penuh dengan jarak kecil, mengalir ke bawah dari garis atas daftar.
 * - membuka/menutup tumpukan: seluruh kartu (termasuk yang di belakang kartu 1) keluar dari
 *   pil notification, dengan susunan yang sudah persis seperti keadaan 2.
 * - garis merah (StackMetrics.limit2 / limit3): tidak ada kartu yang turun melewatinya.
 */
object Stack1Animation : StackAnimation {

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
        // kartu lama mengintip ke bawah di balik kartu depan: tiap level lebih rendah dan
        // lebih kecil, dan kartu depan naik secukupnya supaya level paling bawah tetap di garis merah
        val peek = STACK1_PEEK_DP * m.density
        val levels = min(n - 1, STACK1_PEEK_MAX)
        var front = min(base, m.limit2 - peek * levels)
        if (front < m.top2 + m.hs[0]) front = base

        out.bottom[0] = front
        out.scale[0] = 1f
        out.kind[0] = 0
        for (i in 1 until n) {
            val j = min(i, STACK1_PEEK_MAX)
            out.bottom[i] = front + peek * j
            out.scale[i] = (1f - STACK1_PEEK_SCALE * j).coerceAtLeast(0.88f)
            out.kind[i] = 1
        }
        clampToLine(out, m.limit2)
        return out
    }

    override fun state3(m: StackMetrics): StackLayout = plainList(m.hs, m.listTop, m.gap3)

    // kartu 2 dan seterusnya bergerak bersama: begitu kartu 1 naik, kartu 2 "grow in" dan
    // SEMUA kartu sesudahnya ikut tumbuh dengan cara yang sama (tanpa jeda bertingkat)
    override fun compose(c: StackCompose) {
        val n = c.outBottom.size
        if (n == 0) return

        var prev = c.la.bottom[0] + (c.lb.bottom[0] - c.la.bottom[0]) * c.q
        c.outBottom[0] = prev
        c.outScale[0] = 1f + (c.lb.scale[0] - 1f) * c.q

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
            } else {
                // kartu belakang: ikut kartu 2 (tanpa jeda), jadi growth-nya sama untuk semua
                u = smoothStep(c.q)
                prev = aI + (bI - aI) * u
            }
            c.outBottom[i] = prev
            c.outScale[i] = c.la.scale[i] + (c.lb.scale[i] - c.la.scale[i]) * u
        }

        for (i in 0 until n) {
            c.outFinal[i] = c.outBottom[i]
            c.outOpen[i] = 1f
        }
        // ANIMASI BUKA/TUTUP (c.a: 0 <-> 1)
        // seluruh tumpukan keluar dari pil notification (dan masuk kembali ke pil saat ditutup):
        // semua kartu memakai satu progres yang sama, jadi susunan kartu di belakang kartu 1 tetap
        // seperti keadaan 2 - menggeser pil tidak mengubah posisi kartu satu terhadap yang lain.
        if (c.a < 1f) {
            val a0 = (c.a * c.firstSpeed).coerceAtMost(1f)
            val e0 = openProgress(0, n, a0, c.openStagger)
            for (i in 0 until n) {
                c.outBottom[i] = c.origin + (c.outFinal[i] - c.origin) * e0
                c.outOpen[i] = e0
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
