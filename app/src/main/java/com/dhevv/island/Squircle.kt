package com.dhevv.island

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.min

/**
 * Sudut "continuous" ala iOS: lengkungannya mulai lebih awal dan menyatu halus dengan sisi lurus,
 * jadi tidak ada patahan seperti rounded-rect biasa.
 *
 * Saat bentuknya masih pil (radius = setengah tinggi) sudutnya lingkaran penuh, lalu begitu island
 * melebar sudutnya berubah halus jadi continuous. Titik kontrol dua bentuk itu diinterpolasi,
 * jadi tidak ada lompatan bentuk.
 */
object Squircle {
    // satu sudut (radius 1), sudut di (0,0), sisi atas ke kiri (-x), sisi kanan ke bawah (+y)
    private val CIRCLE = floatArrayOf(
        -1f, 0f,
        -0.82447f, 0f, -0.65201f, 0.04620f, -0.5f, 0.13397f,
        -0.34799f, 0.22174f, -0.22174f, 0.34799f, -0.13397f, 0.5f,
        -0.04620f, 0.65201f, 0f, 0.82447f, 0f, 1f,
    )
    private val SMOOTH = floatArrayOf(
        -1.52866f, 0f,
        -1.08849f, 0f, -0.86840f, 0f, -0.63149f, 0.07491f,
        -0.37282f, 0.16905f, -0.16905f, 0.37282f, -0.07491f, 0.63149f,
        0f, 0.86840f, 0f, 1.08849f, 0f, 1.52866f,
    )
    private const val EXT = 0.52866f
    private val t = FloatArray(20)

    /** Isi [p] dengan bentuk island di [r] dengan radius [radius]. */
    fun build(p: Path, r: RectF, radius: Float) {
        p.reset()
        val w = r.width()
        val h = r.height()
        if (w <= 0f || h <= 0f) return
        val half = min(w, h) / 2f
        var rad = min(radius, half)
        if (rad <= 0.5f) {
            p.addRect(r, Path.Direction.CW)
            return
        }
        // seberapa "continuous": 0 = pil/lingkaran, 1 = sudut iOS penuh
        val m = (((half / rad) - 1f) / EXT).coerceIn(0f, 1f)
        val ext = 1f + EXT * m
        if (ext * rad > half) rad = half / ext
        for (i in 0 until 20) t[i] = CIRCLE[i] + (SMOOTH[i] - CIRCLE[i]) * m
        val e = ext * rad
        val L = r.left
        val T = r.top
        val R = r.right
        val B = r.bottom
        p.moveTo(L + e, T)
        // kanan atas: X = R + x*rad, Y = T + y*rad
        p.lineTo(R + t[0] * rad, T + t[1] * rad)
        for (k in 0 until 3) {
            val o = 2 + k * 6
            p.cubicTo(R + t[o] * rad, T + t[o + 1] * rad, R + t[o + 2] * rad, T + t[o + 3] * rad, R + t[o + 4] * rad, T + t[o + 5] * rad)
        }
        // kanan bawah: X = R - y*rad, Y = B + x*rad
        p.lineTo(R - t[1] * rad, B + t[0] * rad)
        for (k in 0 until 3) {
            val o = 2 + k * 6
            p.cubicTo(R - t[o + 1] * rad, B + t[o] * rad, R - t[o + 3] * rad, B + t[o + 2] * rad, R - t[o + 5] * rad, B + t[o + 4] * rad)
        }
        // kiri bawah: X = L - x*rad, Y = B - y*rad
        p.lineTo(L - t[0] * rad, B - t[1] * rad)
        for (k in 0 until 3) {
            val o = 2 + k * 6
            p.cubicTo(L - t[o] * rad, B - t[o + 1] * rad, L - t[o + 2] * rad, B - t[o + 3] * rad, L - t[o + 4] * rad, B - t[o + 5] * rad)
        }
        // kiri atas: X = L + y*rad, Y = T - x*rad
        p.lineTo(L + t[1] * rad, T - t[0] * rad)
        for (k in 0 until 3) {
            val o = 2 + k * 6
            p.cubicTo(L + t[o + 1] * rad, T - t[o] * rad, L + t[o + 3] * rad, T - t[o + 2] * rad, L + t[o + 5] * rad, T - t[o + 4] * rad)
        }
        p.close()
    }
}
