package com.twinview.app.imaging.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Pure geometry used by the OpenCV steps (kept free of OpenCV so it can be unit-tested on the JVM). */
object Geometry {
    data class Pt(val x: Double, val y: Double)

    /** Orders 4 corners as top-left, top-right, bottom-right, bottom-left (image coordinates, y down). */
    fun orderCorners(points: List<Pt>): List<Pt> {
        require(points.size == 4) { "Exactly 4 corners are required" }
        val tl = points.minBy { it.x + it.y }
        val br = points.maxBy { it.x + it.y }
        val rest = points.filter { it !== tl && it !== br }
        require(rest.size == 2) { "Degenerate quadrilateral" }
        // Of the remaining two, top-right has the larger x - y.
        val tr = rest.maxBy { it.x - it.y }
        val bl = rest.first { it !== tr }
        return listOf(tl, tr, br, bl)
    }

    /** Output size of a perspective warp for ordered corners: the longer of each pair of opposite edges. */
    fun warpSize(ordered: List<Pt>): Pair<Int, Int> {
        val (tl, tr, br, bl) = ordered
        val w = max(dist(tl, tr), dist(bl, br))
        val h = max(dist(tl, bl), dist(tr, br))
        return w.roundToInt().coerceAtLeast(1) to h.roundToInt().coerceAtLeast(1)
    }

    /** Shoelace area of a polygon. */
    fun area(points: List<Pt>): Double {
        var s = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            s += a.x * b.y - b.x * a.y
        }
        return abs(s) / 2.0
    }

    /** Angle of a segment in degrees, normalised to (-90, 90]; positive = sloping down to the right (y down). */
    fun segmentAngleDeg(x1: Double, y1: Double, x2: Double, y2: Double): Double {
        var a = Math.toDegrees(atan2(y2 - y1, x2 - x1))
        while (a <= -90.0) a += 180.0
        while (a > 90.0) a -= 180.0
        return a
    }

    /**
     * Dominant skew from near-horizontal text/edge lines: the median angle of segments within
     * [maxAbsDeg]. Returns null when fewer than [minLines] qualify (not enough evidence to rotate).
     */
    fun dominantSkewDeg(anglesDeg: List<Double>, maxAbsDeg: Double, minLines: Int): Double? {
        val near = anglesDeg.filter { abs(it) <= maxAbsDeg }.sorted()
        if (near.size < minLines) return null
        val mid = near.size / 2
        return if (near.size % 2 == 1) near[mid] else (near[mid - 1] + near[mid]) / 2.0
    }

    /** Percentile (0..100) of a 256-bin histogram; returns the bin index. */
    fun histogramPercentile(hist: DoubleArray, percentile: Double): Int {
        require(hist.size == 256) { "Expected a 256-bin histogram" }
        val total = hist.sum()
        if (total <= 0.0) return 0
        val target = total * (percentile.coerceIn(0.0, 100.0) / 100.0)
        var acc = 0.0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return 255
    }

    /** Linear stretch mapping [lo, hi] onto [0, 255], gain capped at [maxGain]. Returns (alpha, beta) for convertTo. */
    fun stretch(lo: Int, hi: Int, maxGain: Double): Pair<Double, Double> {
        if (hi <= lo) return 1.0 to 0.0
        val alpha = (255.0 / (hi - lo)).coerceAtMost(maxGain)
        val beta = -lo * alpha
        return alpha to beta
    }

    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)
}
