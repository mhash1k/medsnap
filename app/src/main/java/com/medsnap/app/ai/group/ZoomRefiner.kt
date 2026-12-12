package com.medsnap.app.ai.group

import com.medsnap.app.domain.model.BBox
import com.medsnap.app.domain.model.DetClass
import com.medsnap.app.domain.model.Detection
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Second look at small strips. The strip model learnt pockets mostly from close-ups; in a photo of several pieces
 * each pocket is a few pixels after the photo is shrunk to the model's input, and most are missed. For every
 * strip that is small in the photo, this cuts out a square around it (so the strip fills about [TARGET_RATIO] of
 * it, like a close-up), runs the model on that, and uses the pockets found there for that strip.
 */
object ZoomRefiner {
    /** Strip's long side / crop side: how large a single piece is in a typical training close-up. */
    const val TARGET_RATIO = 0.6f
    /** Strips whose long side is at least this share of the photo's long side are already close-ups. */
    const val ZOOM_BELOW = 0.6f

    suspend fun refine(
        detections: List<Detection>,
        imageWidth: Int,
        imageHeight: Int,
        targetRatio: Float = TARGET_RATIO,
        zoomBelow: Float = ZOOM_BELOW,
        detectIn: suspend (BBox) -> List<Detection>,
    ): List<Detection> {
        val strips = detections.filter { it.cls == DetClass.STRIP }
        if (strips.isEmpty()) return detections
        val longSide = max(imageWidth, imageHeight).toFloat()
        val small = strips.filter { side(it) / longSide < zoomBelow }
        if (small.isEmpty()) return detections

        val pockets = detections.filter { it.cls.isPiece }.toMutableList()
        for (group in sameStripGroups(small)) {
            val b = group.map { it.box }.reduce { a, o -> a.union(o) }
            val half = max(b.width, b.height) / targetRatio / 2f
            val crop = BBox(
                max(0f, b.cx - half), max(0f, b.cy - half),
                min(imageWidth.toFloat(), b.cx + half), min(imageHeight.toFloat(), b.cy + half),
            )
            if (crop.width < 8f || crop.height < 8f) continue
            val found = detectIn(crop).filter { it.cls.isPiece }.map { shift(it, crop.left, crop.top) }
            val mine = found.filter { p -> owner(p, strips)?.let { o -> group.any { it === o } } == true }
            if (mine.isEmpty()) continue // keep what the first look found
            pockets.removeAll { p -> owner(p, strips)?.let { o -> group.any { it === o } } == true }
            pockets += mine
        }
        // One pocket seen by two looks (neighbouring crops overlap): keep the surer one.
        val unique = mutableListOf<Detection>()
        for (p in pockets.sortedByDescending { it.confidence }) {
            if (unique.none { dist(it, p) < 0.5f * sqrt(min(area(it), area(p))) }) unique += p
        }
        return detections.filter { !it.cls.isPiece } + unique
    }

    /** One medicine detected two or three times over the same piece: look at it once. */
    fun sameStripGroups(strips: List<Detection>): List<List<Detection>> {
        val groups = mutableListOf<MutableList<Detection>>()
        for (s in strips.sortedByDescending { it.confidence }) {
            val g = groups.firstOrNull { g -> g.any { it.label == s.label && near(it, s) } }
            if (g != null) g += s else groups += mutableListOf(s)
        }
        return groups
    }

    private fun near(a: Detection, b: Detection): Boolean {
        val reach = 0.15f * sqrt(min(area(a), area(b)))
        return a.box.expand(reach).iou(b.box) > 0f || a.box.distanceTo(b.cx, b.cy) <= reach || b.box.distanceTo(a.cx, a.cy) <= reach
    }

    /** The strip a pocket belongs to: the nearest one whose outline (plus 5%) holds its centre. */
    fun owner(p: Detection, strips: List<Detection>): Detection? =
        strips.filter { it.containsPoint(p.cx, p.cy, 0.05f * sqrt(area(it))) }.minByOrNull { dist(it, p) }

    private fun side(d: Detection): Float = max(d.box.width, d.box.height)
    private fun area(d: Detection): Float = d.obb?.area ?: d.box.area
    private fun dist(a: Detection, b: Detection): Float {
        val dx = a.cx - b.cx
        val dy = a.cy - b.cy
        return sqrt(dx * dx + dy * dy)
    }

    private fun shift(d: Detection, dx: Float, dy: Float): Detection = d.copy(
        box = BBox(d.box.left + dx, d.box.top + dy, d.box.right + dx, d.box.bottom + dy),
        obb = d.obb?.copy(cx = d.obb.cx + dx, cy = d.obb.cy + dy),
    )
}
