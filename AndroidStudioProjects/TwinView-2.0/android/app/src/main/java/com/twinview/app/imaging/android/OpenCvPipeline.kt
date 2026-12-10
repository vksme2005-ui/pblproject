package com.twinview.app.imaging.android

import android.graphics.Bitmap
import com.twinview.app.imaging.core.Geometry
import com.twinview.app.imaging.core.PhotoKind
import com.twinview.app.imaging.core.PipelineConfig
import com.twinview.app.imaging.core.ProcessingStep
import com.twinview.app.imaging.core.QualityMetrics
import com.twinview.app.imaging.core.StepStatus
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Loads the OpenCV native library once. Returns false (never throws) if it cannot be loaded. */
object OpenCvRuntime {
    @Volatile private var loaded: Boolean? = null

    fun ensureLoaded(): Boolean {
        loaded?.let { return it }
        synchronized(this) {
            loaded?.let { return it }
            val ok = try { OpenCVLoader.initLocal() } catch (_: Throwable) { false }
            loaded = ok
            return ok
        }
    }
}

class PipelineOutput(
    /** Null when processing failed; the caller keeps the original either way. */
    val processed: Bitmap?,
    val metrics: QualityMetrics?,
    val steps: List<ProcessingStep>,
    val error: String?,
)

/**
 * The Milestone 1 on-device pipeline. Input bitmaps are never modified. Every step is isolated:
 * if one fails it is recorded as FAILED and the pipeline continues with the previous image, so a
 * single bad step never loses the photo.
 *
 * Order: resize -> quality metrics (on the unenhanced image) -> perspective correction + crop
 * (nameplates) -> rotation correction -> denoise -> contrast stretch -> CLAHE -> sharpen ->
 * detail crop (machines/components).
 */
class OpenCvPipeline(private val config: PipelineConfig) {

    fun process(input: Bitmap, kind: PhotoKind, originalWidth: Int, originalHeight: Int): PipelineOutput {
        val steps = mutableListOf<ProcessingStep>()
        if (!OpenCvRuntime.ensureLoaded()) {
            return PipelineOutput(null, null, listOf(ProcessingStep("opencv_init", StepStatus.FAILED, detail = "OpenCV native library could not be loaded")), "OpenCV unavailable")
        }
        val mats = MatBag()
        try {
            val rgba = mats.track(Mat())
            Utils.bitmapToMat(ensureArgb(input), rgba)
            var img = mats.track(Mat())
            Imgproc.cvtColor(rgba, img, Imgproc.COLOR_RGBA2BGR)

            // 1. Resize / normalise to an 8-bit BGR image no larger than maxLongEdgePx.
            img = step(steps, "resize", mapOf("maxLongEdgePx" to config.maxLongEdgePx), img) { src ->
                val scale = config.maxLongEdgePx.toDouble() / max(src.cols(), src.rows())
                if (scale >= 1.0) null to "already within ${config.maxLongEdgePx}px"
                else mats.track(Mat()).also { Imgproc.resize(src, it, Size(), scale, scale, Imgproc.INTER_AREA) } to "scale=${"%.3f".format(scale)}"
            }

            // 2. Quality metrics on the unenhanced image.
            val metrics = try {
                measure(img, originalWidth, originalHeight, mats).also {
                    steps += ProcessingStep("quality_metrics", StepStatus.APPLIED, mapOf("analysisLongEdgePx" to config.analysisLongEdgePx))
                }
            } catch (e: Exception) {
                steps += ProcessingStep("quality_metrics", StepStatus.FAILED, detail = e.message)
                null
            }

            // 3. Perspective correction (+ crop to the plate) for nameplates.
            var perspectiveApplied = false
            val p = config.perspective
            if (p.enabled && kind in p.kinds) {
                img = step(steps, "perspective_correction", mapOf("minAreaFraction" to p.minAreaFraction, "epsilon" to p.approxEpsilonFraction), img) { src ->
                    val warped = perspective(src, mats)
                    if (warped == null) null to "no plate-shaped quadrilateral found"
                    else { perspectiveApplied = true; warped to "warped to ${warped.cols()}x${warped.rows()}" }
                }
            } else steps += skipped("perspective_correction", if (!p.enabled) "disabled" else "not used for ${kind.wire}")

            // 4. Rotation correction (deskew), only when the perspective warp did not already straighten it.
            val d = config.deskew
            if (d.enabled && kind in d.kinds && !perspectiveApplied) {
                img = step(steps, "rotation_correction", mapOf("maxAngleDeg" to d.maxAngleDeg, "minAngleDeg" to d.minAngleDeg), img) { src ->
                    val angle = skewAngle(src, mats)
                    when {
                        angle == null -> null to "not enough straight lines to measure skew"
                        abs(angle) < d.minAngleDeg -> null to "skew ${"%.2f".format(angle)} deg below threshold"
                        else -> rotate(src, angle, mats) to "rotated ${"%.2f".format(angle)} deg"
                    }
                }
            } else steps += skipped("rotation_correction", when {
                !d.enabled -> "disabled"
                perspectiveApplied -> "perspective correction already straightened the image"
                else -> "not used for ${kind.wire}"
            })

            // 5. Noise reduction (edge-preserving).
            val dn = config.denoise
            img = if (dn.enabled) step(steps, "denoise", mapOf("method" to "bilateral", "d" to dn.diameter, "sigmaColor" to dn.sigmaColor, "sigmaSpace" to dn.sigmaSpace), img) { src ->
                mats.track(Mat()).also { Imgproc.bilateralFilter(src, it, dn.diameter, dn.sigmaColor, dn.sigmaSpace) } to null
            } else img.also { steps += skipped("denoise", "disabled") }

            // 6. Brightness / contrast: percentile stretch on luminance.
            val c = config.contrast
            img = if (c.enabled) step(steps, "brightness_contrast", mapOf("lowPct" to c.lowPercentile, "highPct" to c.highPercentile, "maxGain" to c.maxGain), img) { src ->
                val (lo, hi) = lumaPercentiles(src, c.lowPercentile, c.highPercentile, mats)
                val (alpha, beta) = Geometry.stretch(lo, hi, c.maxGain)
                if (alpha < c.minGain) null to "gain ${"%.2f".format(alpha)} below minimum"
                else mats.track(Mat()).also { src.convertTo(it, -1, alpha, beta) } to "lo=$lo hi=$hi gain=${"%.2f".format(alpha)}"
            } else img.also { steps += skipped("brightness_contrast", "disabled") }

            // 7. CLAHE on the L channel of Lab.
            val cl = config.clahe
            img = if (cl.enabled) step(steps, "clahe", mapOf("clipLimit" to cl.clipLimit, "tileGrid" to cl.tileGrid), img) { src ->
                clahe(src, cl.clipLimit, cl.tileGrid, mats) to null
            } else img.also { steps += skipped("clahe", "disabled") }

            // 8. Sharpening (unsharp mask).
            val sh = config.sharpen
            img = if (sh.enabled) step(steps, "sharpen", mapOf("sigma" to sh.sigma, "amount" to sh.amount), img) { src ->
                val blur = mats.track(Mat())
                Imgproc.GaussianBlur(src, blur, Size(0.0, 0.0), sh.sigma)
                mats.track(Mat()).also { Core.addWeighted(src, 1.0 + sh.amount, blur, -sh.amount, 0.0, it) } to null
            } else img.also { steps += skipped("sharpen", "disabled") }

            // 9. Detail crop for machine / component photos (removes empty borders only).
            val cr = config.crop
            if (cr.enabled && kind in cr.kinds) {
                img = step(steps, "region_crop", mapOf("marginFraction" to cr.marginFraction, "minRemovedFraction" to cr.minRemovedFraction), img) { src ->
                    val rect = detailBounds(src, cr.marginFraction, mats)
                    val removed = 1.0 - (rect.width.toDouble() * rect.height) / (src.cols().toDouble() * src.rows())
                    if (removed < cr.minRemovedFraction) null to "only ${"%.0f".format(removed * 100)}% would be removed"
                    else mats.track(mats.track(Mat(src, rect)).clone()) to "cropped to ${rect.width}x${rect.height}"
                }
            } else steps += skipped("region_crop", if (!cr.enabled) "disabled" else if (perspectiveApplied) "already cropped by perspective correction" else "not used for ${kind.wire}")

            val outRgba = mats.track(Mat())
            Imgproc.cvtColor(img, outRgba, Imgproc.COLOR_BGR2RGBA)
            val out = Bitmap.createBitmap(outRgba.cols(), outRgba.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(outRgba, out)
            return PipelineOutput(out, metrics, steps, null)
        } catch (e: Throwable) {
            // Out-of-memory or an unexpected native error: report it; the original is untouched.
            steps += ProcessingStep("pipeline", StepStatus.FAILED, detail = "${e.javaClass.simpleName}: ${e.message}")
            return PipelineOutput(null, null, steps, e.message ?: e.javaClass.simpleName)
        } finally {
            mats.releaseAll()
        }
    }

    // ---- steps --------------------------------------------------------------------------------

    /** Runs one step; a null result means SKIPPED (keep input), an exception means FAILED (keep input). */
    private inline fun step(
        steps: MutableList<ProcessingStep>,
        name: String,
        params: Map<String, Any?>,
        input: Mat,
        block: (Mat) -> Pair<Mat?, String?>,
    ): Mat {
        val t0 = System.nanoTime()
        return try {
            val (result, detail) = block(input)
            val ms = (System.nanoTime() - t0) / 1_000_000
            if (result == null) { steps += ProcessingStep(name, StepStatus.SKIPPED, params, detail, ms); input }
            else { steps += ProcessingStep(name, StepStatus.APPLIED, params, detail, ms); result }
        } catch (e: Exception) {
            steps += ProcessingStep(name, StepStatus.FAILED, params, "${e.javaClass.simpleName}: ${e.message}", (System.nanoTime() - t0) / 1_000_000)
            input
        }
    }

    private fun skipped(name: String, why: String) = ProcessingStep(name, StepStatus.SKIPPED, detail = why)

    internal fun measure(bgr: Mat, originalWidth: Int, originalHeight: Int, mats: MatBag): QualityMetrics {
        val gray = mats.track(Mat())
        Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
        val scale = config.analysisLongEdgePx.toDouble() / max(gray.cols(), gray.rows())
        val a = if (scale < 1.0) mats.track(Mat()).also { Imgproc.resize(gray, it, Size(), scale, scale, Imgproc.INTER_AREA) } else gray
        val total = (a.cols() * a.rows()).toDouble()

        val lap = mats.track(Mat())
        Imgproc.Laplacian(a, lap, CvType.CV_64F)
        val lapMean = MatOfDouble(); val lapStd = MatOfDouble()
        Core.meanStdDev(lap, lapMean, lapStd)
        val sharpness = lapStd.toArray()[0].let { it * it }

        val mean = MatOfDouble(); val std = MatOfDouble()
        Core.meanStdDev(a, mean, std)

        val mask = mats.track(Mat())
        Core.inRange(a, Scalar(250.0), Scalar(255.0), mask)
        val highlight = Core.countNonZero(mask) / total
        Core.inRange(a, Scalar(0.0), Scalar(5.0), mask)
        val shadow = Core.countNonZero(mask) / total

        val edges = mats.track(Mat())
        Imgproc.Canny(a, edges, 50.0, 150.0)
        val edgeDensity = Core.countNonZero(edges) / total

        val meanLuma = mean.toArrayOrZero()
        val lumaStd = std.toArrayOrZero()
        listOf(lapMean, lapStd, mean, std).forEach { it.release() }
        return QualityMetrics(
            width = originalWidth, height = originalHeight,
            sharpness = sharpness, meanLuma = meanLuma, lumaStdDev = lumaStd,
            highlightClip = highlight, shadowClip = shadow, edgeDensity = edgeDensity,
        )
    }

    private fun MatOfDouble.toArrayOrZero(): Double = toArray().firstOrNull() ?: 0.0

    /** Finds the largest convex quadrilateral (a nameplate) and warps it to a straight rectangle. */
    private fun perspective(src: Mat, mats: MatBag): Mat? {
        val p = config.perspective
        val gray = mats.track(Mat())
        Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY)
        Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
        val edges = mats.track(Mat())
        Imgproc.Canny(gray, edges, 50.0, 150.0)
        Imgproc.dilate(edges, edges, mats.track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))))
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(edges, contours, mats.track(Mat()), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        contours.forEach { mats.track(it) }
        val imageArea = src.cols().toDouble() * src.rows()
        val candidates = contours.sortedByDescending { Imgproc.contourArea(it) }.take(10)
        for (c in candidates) {
            if (Imgproc.contourArea(c) < p.minAreaFraction * imageArea) break
            val curve = mats.track(MatOfPoint2f(*c.toArray()))
            val approx = mats.track(MatOfPoint2f())
            Imgproc.approxPolyDP(curve, approx, p.approxEpsilonFraction * Imgproc.arcLength(curve, true), true)
            val pts = approx.toArray()
            if (pts.size != 4) continue
            if (!Imgproc.isContourConvex(mats.track(MatOfPoint(*pts)))) continue
            val ordered = Geometry.orderCorners(pts.map { Geometry.Pt(it.x, it.y) })
            if (Geometry.area(ordered) < p.minAreaFraction * imageArea) continue
            val (w, h) = Geometry.warpSize(ordered)
            val srcQuad = mats.track(MatOfPoint2f(*ordered.map { Point(it.x, it.y) }.toTypedArray()))
            val dstQuad = mats.track(MatOfPoint2f(Point(0.0, 0.0), Point(w - 1.0, 0.0), Point(w - 1.0, h - 1.0), Point(0.0, h - 1.0)))
            val m = mats.track(Imgproc.getPerspectiveTransform(srcQuad, dstQuad))
            return mats.track(Mat()).also { Imgproc.warpPerspective(src, it, m, Size(w.toDouble(), h.toDouble()), Imgproc.INTER_LINEAR) }
        }
        return null
    }

    /** Median angle of long, near-horizontal line segments (text baselines, plate edges). */
    private fun skewAngle(src: Mat, mats: MatBag): Double? {
        val d = config.deskew
        val gray = mats.track(Mat())
        Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY)
        val edges = mats.track(Mat())
        Imgproc.Canny(gray, edges, 50.0, 150.0)
        val lines = mats.track(Mat())
        val minLen = d.minLineFraction * src.cols()
        Imgproc.HoughLinesP(edges, lines, 1.0, Math.PI / 180, 80, minLen, 10.0)
        val angles = ArrayList<Double>(lines.rows())
        for (i in 0 until lines.rows()) {
            val l = lines.get(i, 0) ?: continue
            angles += Geometry.segmentAngleDeg(l[0], l[1], l[2], l[3])
        }
        return Geometry.dominantSkewDeg(angles, d.maxAngleDeg, d.minLines)
    }

    /** Rotates by [angleDeg] (positive = counter-clockwise on screen), keeping the full image. */
    private fun rotate(src: Mat, angleDeg: Double, mats: MatBag): Mat {
        val center = Point(src.cols() / 2.0, src.rows() / 2.0)
        val m = mats.track(Imgproc.getRotationMatrix2D(center, angleDeg, 1.0))
        val rad = Math.toRadians(angleDeg)
        val cos = abs(Math.cos(rad)); val sin = abs(Math.sin(rad))
        val nw = (src.rows() * sin + src.cols() * cos).roundToInt()
        val nh = (src.rows() * cos + src.cols() * sin).roundToInt()
        m.put(0, 2, m.get(0, 2)[0] + nw / 2.0 - center.x)
        m.put(1, 2, m.get(1, 2)[0] + nh / 2.0 - center.y)
        return mats.track(Mat()).also {
            Imgproc.warpAffine(src, it, m, Size(nw.toDouble(), nh.toDouble()), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
        }
    }

    private fun lumaPercentiles(src: Mat, lowPct: Double, highPct: Double, mats: MatBag): Pair<Int, Int> {
        val gray = mats.track(Mat())
        Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY)
        val hist = mats.track(Mat())
        Imgproc.calcHist(listOf(gray), mats.track(MatOfInt(0)), mats.track(Mat()), hist, mats.track(MatOfInt(256)), mats.track(MatOfFloat(0f, 256f)))
        val bins = DoubleArray(256) { hist.get(it, 0)[0] }
        return Geometry.histogramPercentile(bins, lowPct) to Geometry.histogramPercentile(bins, highPct)
    }

    private fun clahe(src: Mat, clip: Double, grid: Int, mats: MatBag): Mat {
        val lab = mats.track(Mat())
        Imgproc.cvtColor(src, lab, Imgproc.COLOR_BGR2Lab)
        val channels = ArrayList<Mat>(3)
        Core.split(lab, channels)
        channels.forEach { mats.track(it) }
        val c = Imgproc.createCLAHE(clip, Size(grid.toDouble(), grid.toDouble()))
        c.apply(channels[0], channels[0])
        Core.merge(channels, lab)
        return mats.track(Mat()).also { Imgproc.cvtColor(lab, it, Imgproc.COLOR_Lab2BGR) }
    }

    /** Bounding box of edge detail plus a margin; used to drop empty borders. */
    private fun detailBounds(src: Mat, marginFraction: Double, mats: MatBag): Rect {
        val gray = mats.track(Mat())
        Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY)
        val edges = mats.track(Mat())
        Imgproc.Canny(gray, edges, 50.0, 150.0)
        val nz = mats.track(Mat())
        Core.findNonZero(edges, nz)
        if (nz.empty()) return Rect(0, 0, src.cols(), src.rows())
        val r = Imgproc.boundingRect(nz)
        val mx = (src.cols() * marginFraction).roundToInt()
        val my = (src.rows() * marginFraction).roundToInt()
        val x = max(0, r.x - mx); val y = max(0, r.y - my)
        val w = min(src.cols() - x, r.width + 2 * mx); val h = min(src.rows() - y, r.height + 2 * my)
        return Rect(x, y, w, h)
    }

    private fun ensureArgb(b: Bitmap): Bitmap =
        if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
}

/** Collects every Mat created during a run so native memory is always released. */
class MatBag {
    private val mats = ArrayList<Mat>()
    fun <T : Mat> track(m: T): T { mats += m; return m }
    fun releaseAll() { mats.forEach { runCatching { it.release() } }; mats.clear() }
}
