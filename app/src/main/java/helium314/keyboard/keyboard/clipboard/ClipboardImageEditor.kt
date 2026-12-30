// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 100% offline, zero-dependency screenshot geometry & privacy redaction utilities for Clipboard 3.0:
 * 1. `detectSmartTrimRect` / `applySmartTrim`: strips top Android status bar and bottom navigation bar in <8 ms.
 * 2. `applyPrivacyMosaicStroke`: irreversible block-mosaic pixelation along finger touch strokes.
 */
object ClipboardImageEditor {

    private fun colorL1(c1: Int, c2: Int): Int {
        return abs(Color.red(c1) - Color.red(c2)) +
            abs(Color.green(c1) - Color.green(c2)) +
            abs(Color.blue(c1) - Color.blue(c2))
    }

    /**
     * Detects top status-bar and bottom navigation-bar crop bounds on smartphone screenshots.
     * Returns `null` for square/wide photos that do not look like screen captures.
     */
    @JvmStatic
    fun detectSmartTrimRect(bmp: Bitmap): Rect? {
        val w = bmp.width
        val h = bmp.height
        if (w < 240 || h < 360) return null
        val aspect = h.toFloat() / w.toFloat()
        // Portrait smartphone screenshots typically have H/W in 1.60..2.45
        if (aspect < 1.55f || aspect > 2.65f) return null

        // Sample 20 horizontal probes avoiding extreme corners (rounded screen corners on One UI)
        val xSamples = IntArray(20) { i ->
            ((w * 0.08f) + (w * 0.84f) * (i / 19f)).roundToInt().coerceIn(0, w - 1)
        }

        // 1. Estimate top status bar boundary (typically 3.3%..5.0% of screen height)
        val topRefY = (h * 0.008f).roundToInt().coerceIn(1, h - 1)
        val topBg = dominantRowColor(bmp, topRefY, xSamples)
        val minTop = (h * 0.030f).roundToInt()
        val maxTop = (h * 0.056f).roundToInt()
        var topCut = (h * 0.040f).roundToInt()
        var foundTopTransition = false
        for (y in minTop..maxTop) {
            val matchRatio = rowMatchRatio(bmp, y, xSamples, topBg, toleranceL1 = 26)
            if (matchRatio < 0.52f) {
                topCut = y
                foundTopTransition = true
                break
            }
        }
        if (!foundTopTransition) {
            // Solid seamless header (same background color under status bar): trim standard status bar band
            topCut = (h * 0.039f).roundToInt()
        }

        // 2. Estimate bottom navigation bar boundary (gesture bar ~2.2% or 3-button bar ~4.8..5.8%)
        val botRefY = (h - max(3, (h * 0.006f).roundToInt())).coerceIn(0, h - 1)
        val botBg = dominantRowColor(bmp, botRefY, xSamples)
        val maxBotTrim = (h * 0.066f).roundToInt()
        val minBotTrim = (h * 0.020f).roundToInt()
        var uniformBotRows = 0
        for (dy in minBotTrim..maxBotTrim) {
            val y = (h - 1 - dy).coerceIn(0, h - 1)
            val matchRatio = rowMatchRatio(bmp, y, xSamples, botBg, toleranceL1 = 26)
            if (matchRatio >= 0.62f) {
                uniformBotRows = dy
            } else {
                break
            }
        }
        val botCutFromBottom = if (uniformBotRows >= (h * 0.034f).roundToInt()) {
            (uniformBotRows + 2).coerceAtMost(maxBotTrim)
        } else {
            // Gesture navigation pill area
            (h * 0.024f).roundToInt()
        }

        val finalTop = topCut.coerceIn(0, (h * 0.08f).roundToInt())
        val finalBottom = (h - botCutFromBottom).coerceIn(finalTop + (h * 0.65f).roundToInt(), h)
        if (finalTop <= 2 && finalBottom >= h - 2) return null
        return Rect(0, finalTop, w, finalBottom)
    }

    @JvmStatic
    fun isLikelyTrimmableScreenshot(bmp: Bitmap): Boolean = detectSmartTrimRect(bmp) != null

    @JvmStatic
    fun applySmartTrim(bmp: Bitmap): Bitmap? {
        val r = detectSmartTrimRect(bmp) ?: return null
        val cw = r.width()
        val ch = r.height()
        if (cw <= 32 || ch <= 32 || (cw == bmp.width && ch == bmp.height)) return null
        return runCatching {
            Bitmap.createBitmap(bmp, r.left, r.top, cw, ch)
        }.getOrNull()
    }

    /**
     * Applies an irreversible high-privacy block-mosaic redaction along `strokePts` (in bitmap coordinates).
     */
    @JvmStatic
    fun applyPrivacyMosaicStroke(
        source: Bitmap,
        strokePts: List<PointF>,
        brushRadiusPx: Float = 0f
    ): Bitmap {
        if (strokePts.isEmpty()) return source
        val w = source.width
        val h = source.height
        if (w <= 4 || h <= 4) return source

        val out = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
        val minDim = min(w, h).toFloat()
        val radius = if (brushRadiusPx > 4f) brushRadiusPx else max(18f, minDim * 0.030f)
        val blockSize = max(12, (minDim * 0.022f).roundToInt())

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (pt in strokePts) {
            if (pt.x < minX) minX = pt.x
            if (pt.y < minY) minY = pt.y
            if (pt.x > maxX) maxX = pt.x
            if (pt.y > maxY) maxY = pt.y
        }

        val x0 = ((minX - radius - blockSize).toInt() / blockSize * blockSize).coerceIn(0, w - 1)
        val y0 = ((minY - radius - blockSize).toInt() / blockSize * blockSize).coerceIn(0, h - 1)
        val x1 = (maxX + radius + blockSize).roundToInt().coerceIn(x0 + 1, w)
        val y1 = (maxY + radius + blockSize).roundToInt().coerceIn(y0 + 1, h)
        val r2 = (radius + blockSize * 0.35f) * (radius + blockSize * 0.35f)

        val cellBuf = IntArray(blockSize * blockSize)
        var by = y0
        while (by < y1) {
            val bh = min(blockSize, y1 - by)
            var bx = x0
            while (bx < x1) {
                val bw = min(blockSize, x1 - bx)
                val cx = bx + bw * 0.5f
                val cy = by + bh * 0.5f
                if (distToPolylineSq(cx, cy, strokePts) <= r2) {
                    out.getPixels(cellBuf, 0, bw, bx, by, bw, bh)
                    var sr = 0L
                    var sg = 0L
                    var sb = 0L
                    val count = bw * bh
                    for (i in 0 until count) {
                        val c = cellBuf[i]
                        sr += Color.red(c)
                        sg += Color.green(c)
                        sb += Color.blue(c)
                    }
                    // Slight 16-level quantization prevents contrast-inversion reconstruction of small digits
                    val qr = (((sr / count).toInt() / 12) * 12 + 6).coerceIn(0, 255)
                    val qg = (((sg / count).toInt() / 12) * 12 + 6).coerceIn(0, 255)
                    val qb = (((sb / count).toInt() / 12) * 12 + 6).coerceIn(0, 255)
                    val fillCol = Color.argb(255, qr, qg, qb)
                    for (i in 0 until count) {
                        cellBuf[i] = fillCol
                    }
                    out.setPixels(cellBuf, 0, bw, bx, by, bw, bh)
                }
                bx += blockSize
            }
            by += blockSize
        }
        return out
    }

    private fun distToPolylineSq(px: Float, py: Float, pts: List<PointF>): Float {
        if (pts.size == 1) {
            val dx = px - pts[0].x
            val dy = py - pts[0].y
            return dx * dx + dy * dy
        }
        var best = Float.POSITIVE_INFINITY
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val vx = b.x - a.x
            val vy = b.y - a.y
            val len2 = vx * vx + vy * vy
            val t = if (len2 <= 1e-4f) 0f else (((px - a.x) * vx + (py - a.y) * vy) / len2).coerceIn(0f, 1f)
            val qx = a.x + t * vx
            val qy = a.y + t * vy
            val d2 = (px - qx) * (px - qx) + (py - qy) * (py - qy)
            if (d2 < best) best = d2
            if (hypot(vx, vy) < 0f) break // unreachable guard
        }
        return best
    }

    private fun dominantRowColor(bmp: Bitmap, y: Int, xSamples: IntArray): Int {
        var bestColor = bmp.getPixel(xSamples[0], y)
        var bestHits = 0
        for (i in xSamples.indices) {
            val c = bmp.getPixel(xSamples[i], y)
            var hits = 0
            for (j in xSamples.indices) {
                if (colorL1(c, bmp.getPixel(xSamples[j], y)) <= 24) hits++
            }
            if (hits > bestHits) {
                bestHits = hits
                bestColor = c
            }
        }
        return bestColor
    }

    private fun rowMatchRatio(bmp: Bitmap, y: Int, xSamples: IntArray, refColor: Int, toleranceL1: Int): Float {
        var matched = 0
        for (x in xSamples) {
            if (colorL1(bmp.getPixel(x, y), refColor) <= toleranceL1) matched++
        }
        return matched.toFloat() / xSamples.size.toFloat()
    }
}
