package com.example.cubecam

import android.graphics.Matrix
import android.graphics.PointF
import androidx.camera.core.ImageProxy
import kotlin.math.cbrt
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

data class CalibData(
    val u: List<PointF>,
    val f: List<PointF>,
    val r: List<PointF>
) {
    companion object {
        fun defaultNormalized(): CalibData = CalibData(
            u = listOf(PointF(0.50f, 0.22f), PointF(0.74f, 0.35f), PointF(0.50f, 0.48f), PointF(0.26f, 0.35f)),
            f = listOf(PointF(0.26f, 0.35f), PointF(0.50f, 0.48f), PointF(0.50f, 0.76f), PointF(0.26f, 0.63f)),
            r = listOf(PointF(0.50f, 0.48f), PointF(0.74f, 0.35f), PointF(0.74f, 0.63f), PointF(0.50f, 0.76f))
        )
    }
}

object CubeVision {
    private val UNIT_QUAD = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
    private val CELL_CENTERS = FloatArray(18).apply {
        var idx = 0
        for (r in 0..2) for (c in 0..2) {
            this[idx++] = (c + 0.5f) / 3f
            this[idx++] = (r + 0.5f) / 3f
        }
    }

    fun computeSamplePoints(calib: CalibData): Pair<List<PointF>, FloatArray> {
        val points = ArrayList<PointF>(27)
        val radii = FloatArray(27)
        val quads = listOf(calib.u, calib.f, calib.r)

        quads.forEachIndexed { faceIdx, q ->
            val dst = floatArrayOf(q[0].x, q[0].y, q[1].x, q[1].y, q[2].x, q[2].y, q[3].x, q[3].y)
            val matrix = Matrix()
            matrix.setPolyToPoly(UNIT_QUAD, 0, dst, 0, 4)

            val mapped = CELL_CENTERS.copyOf()
            matrix.mapPoints(mapped)

            val edge = (0..3).map { i ->
                val j = (i + 1) % 4
                hypot((q[i].x - q[j].x).toDouble(), (q[i].y - q[j].y).toDouble()).toFloat()
            }.average().toFloat()

            for (i in 0 until 9) {
                points.add(PointF(mapped[i * 2], mapped[i * 2 + 1]))
                radii[faceIdx * 9 + i] = max(0.008f, edge * 0.06f)
            }
        }
        return points to radii
    }

    fun sampleFrameLab(
        image: ImageProxy,
        normCenters: List<PointF>,
        normRadii: FloatArray
    ): Array<FloatArray> {
        val w = image.width
        val h = image.height
        val rot = image.imageInfo.rotationDegrees

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uvRowStride = uPlane.rowStride
        val uvPixStride = uPlane.pixelStride

        val out = Array(27) { FloatArray(3) }

        for (i in 0 until 27) {
            val nx = normCenters[i].x
            val ny = normCenters[i].y
            val (bx, by) = when (rot) {
                90 -> ny to (1f - nx)
                180 -> (1f - nx) to (1f - ny)
                270 -> (1f - ny) to nx
                else -> nx to ny
            }

            val cx = (bx * w).toInt()
            val cy = (by * h).toInt()
            val r = max(2, (normRadii[i] * min(w, h)).toInt())

            val x0 = max(0, cx - r)
            val x1 = min(w - 1, cx + r)
            val y0 = max(0, cy - r)
            val y1 = min(h - 1, cy + r)

            var sumL = 0f; var sumA = 0f; var sumB = 0f; var count = 0

            for (py in y0..y1 step 2) {
                for (px in x0..x1 step 2) {
                    val yVal = (yBuf.get(py * yRowStride + px * yPixStride).toInt() and 0xFF)
                    val uvIdx = (py / 2) * uvRowStride + (px / 2) * uvPixStride
                    val uVal = (uBuf.get(uvIdx).toInt() and 0xFF) - 128
                    val vVal = (vBuf.get(uvIdx).toInt() and 0xFF) - 128

                    val rCol = (yVal + 1.370705f * vVal).coerceIn(0f, 255f)
                    val gCol = (yVal - 0.337633f * uVal - 0.698001f * vVal).coerceIn(0f, 255f)
                    val bCol = (yVal + 1.732446f * uVal).coerceIn(0f, 255f)

                    val lab = rgbToOpenCvLab(rCol, gCol, bCol)
                    sumL += lab[0]; sumA += lab[1]; sumB += lab[2]
                    count++
                }
            }
            if (count > 0) {
                out[i][0] = sumL / count
                out[i][1] = sumA / count
                out[i][2] = sumB / count
            }
        }
        return out
    }

    private fun rgbToOpenCvLab(r255: Float, g255: Float, b255: Float): FloatArray {
        fun lin(c: Float): Float {
            val v = c / 255f
            return if (v > 0.04045f) ((v + 0.055f) / 1.055f).pow(2.4f) else v / 12.92f
        }
        val r = lin(r255); val g = lin(g255); val b = lin(b255)
        val x = (r * 0.412453f + g * 0.357580f + b * 0.180423f) / 0.950456f
        val y = (r * 0.212671f + g * 0.715160f + b * 0.072169f)
        val z = (r * 0.019334f + g * 0.119193f + b * 0.950227f) / 1.088754f

        fun f(t: Float): Float = if (t > 0.008856f) cbrt(t) else (7.787f * t + 16f / 116f)
        val fx = f(x); val fy = f(y); val fz = f(z)

        val l = (116f * fy - 16f) * 2.55f
        val a = 500f * (fx - fy) + 128f
        val bLab = 200f * (fy - fz) + 128f
        return floatArrayOf(l, a, bLab)
    }

    fun fitCentroids(
        samples: Array<FloatArray>,
        expectedVis: ByteArray
    ): Result<Array<FloatArray>> {
        val cent = Array(6) { FloatArray(3) }
        for (c in 0 until 6) {
            val matching = (0 until 27).filter { expectedVis[it].toInt() == c }
            if (matching.isEmpty()) {
                return Result.failure(IllegalStateException("Scramble has no ${CubeEngine.FACES[c]}-color sticker visible"))
            }
            for (ch in 0 until 3) {
                val sorted = matching.map { samples[it][ch] }.sorted()
                cent[c][ch] = sorted[sorted.size / 2]
            }
        }
        var spreadSum = 0f
        for (i in 0 until 27) {
            val exp = expectedVis[i].toInt()
            spreadSum += weightedDist(samples[i], cent[exp])
        }
        if (spreadSum / 27f > 25f) {
            return Result.failure(IllegalStateException("View doesn't match scrambled cube. Check orientation & grid."))
        }
        return Result.success(cent)
    }

    fun classify(
        samples: Array<FloatArray>,
        cent: Array<FloatArray>,
        maxD: Float = 40f,
        margin: Float = 4f
    ): ByteArray {
        val obs = ByteArray(27)
        for (i in 0 until 27) {
            var bestIdx = 0; var bestD = Float.MAX_VALUE; var secondD = Float.MAX_VALUE
            for (c in 0 until 6) {
                val d = weightedDist(samples[i], cent[c])
                if (d < bestD) {
                    secondD = bestD
                    bestD = d
                    bestIdx = c
                } else if (d < secondD) {
                    secondD = d
                }
            }
            obs[i] = if (bestD > maxD || (secondD - bestD) < margin) -1 else bestIdx.toByte()
        }
        return obs
    }

    private fun weightedDist(a: FloatArray, b: FloatArray): Float {
        val dl = (a[0] - b[0]) * 0.5f
        val da = a[1] - b[1]
        val db = a[2] - b[2]
        return sqrt(dl * dl + da * da + db * db)
    }
}
