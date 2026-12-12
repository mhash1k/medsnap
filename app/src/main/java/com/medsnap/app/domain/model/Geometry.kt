package com.medsnap.app.domain.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Plain bounding box in image pixels. Used instead of android.graphics.RectF so the logic runs in JVM tests. */
data class BBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val cx: Float get() = (left + right) / 2f
    val cy: Float get() = (top + bottom) / 2f
    val area: Float get() = max(0f, width) * max(0f, height)

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun expand(by: Float) = BBox(left - by, top - by, right + by, bottom + by)

    fun union(o: BBox) = BBox(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))

    fun iou(o: BBox): Float {
        val iw = min(right, o.right) - max(left, o.left)
        val ih = min(bottom, o.bottom) - max(top, o.top)
        if (iw <= 0f || ih <= 0f) return 0f
        val inter = iw * ih
        val u = area + o.area - inter
        return if (u <= 0f) 0f else inter / u
    }

    /** Distance from a point to the box edge (0 when inside). */
    fun distanceTo(x: Float, y: Float): Float {
        val dx = max(max(left - x, 0f), x - right)
        val dy = max(max(top - y, 0f), y - bottom)
        return sqrt(dx * dx + dy * dy)
    }
}

data class Detection(
    val cls: DetClass,
    /** Upright box around the detection (for oriented models: around the tilted box). */
    val box: BBox,
    val confidence: Float,
    /** The model's own class name (e.g. "alcet_5" for a strip, "pocket" for a tablet pocket). */
    val label: String? = null,
    /** The tilted box, from oriented (OBB) models. */
    val obb: RotatedBox? = null,
) {
    val cx: Float get() = obb?.cx ?: box.cx
    val cy: Float get() = obb?.cy ?: box.cy

    /** Whether a point lies inside this detection, grown by [margin] pixels on every side. */
    fun containsPoint(x: Float, y: Float, margin: Float = 0f): Boolean =
        obb?.contains(x, y, margin) ?: box.expand(margin).contains(x, y)

    fun iou(o: Detection): Float = if (obb != null && o.obb != null) obb.iou(o.obb) else box.iou(o.box)
}

/** A box turned by [angle] radians around its centre: how oriented models describe a tilted strip or pocket. */
data class RotatedBox(val cx: Float, val cy: Float, val w: Float, val h: Float, val angle: Float) {
    val area: Float get() = max(0f, w) * max(0f, h)

    fun corners(): List<Pair<Float, Float>> {
        val c = kotlin.math.cos(angle)
        val s = kotlin.math.sin(angle)
        return listOf(-w / 2 to -h / 2, w / 2 to -h / 2, w / 2 to h / 2, -w / 2 to h / 2)
            .map { (x, y) -> (cx + x * c - y * s) to (cy + x * s + y * c) }
    }

    fun bounds(): BBox {
        val p = corners()
        return BBox(p.minOf { it.first }, p.minOf { it.second }, p.maxOf { it.first }, p.maxOf { it.second })
    }

    fun contains(x: Float, y: Float, margin: Float = 0f): Boolean {
        val c = kotlin.math.cos(angle)
        val s = kotlin.math.sin(angle)
        val dx = x - cx
        val dy = y - cy
        val u = dx * c + dy * s // along the box's width
        val v = -dx * s + dy * c // along its height
        return kotlin.math.abs(u) <= w / 2 + margin && kotlin.math.abs(v) <= h / 2 + margin
    }

    /** Overlap / union of two tilted boxes (exact, by clipping one outline against the other). */
    fun iou(o: RotatedBox): Float {
        val inter = polygonArea(clip(corners(), o.corners()))
        val u = area + o.area - inter
        return if (u <= 0f) 0f else (inter / u).coerceIn(0f, 1f)
    }

    private companion object {
        fun cross(a: Pair<Float, Float>, b: Pair<Float, Float>, p: Pair<Float, Float>) =
            (b.first - a.first) * (p.second - a.second) - (b.second - a.second) * (p.first - a.first)

        /** Sutherland-Hodgman: the part of [subject] inside the convex [clipper]. */
        fun clip(subject: List<Pair<Float, Float>>, clipper: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
            // Make the clipper counter-clockwise in its own coordinates so "inside" is cross >= 0.
            val cw = polygonSignedArea(clipper) < 0f
            val clip = if (cw) clipper.reversed() else clipper
            var out = subject
            for (i in clip.indices) {
                if (out.isEmpty()) break
                val a = clip[i]
                val b = clip[(i + 1) % clip.size]
                val input = out
                out = mutableListOf()
                for (j in input.indices) {
                    val p = input[j]
                    val q = input[(j + 1) % input.size]
                    val pIn = cross(a, b, p) >= 0f
                    val qIn = cross(a, b, q) >= 0f
                    if (pIn) out.add(p)
                    if (pIn != qIn) {
                        val d1 = cross(a, b, p)
                        val d2 = cross(a, b, q)
                        val t = d1 / (d1 - d2)
                        out.add((p.first + t * (q.first - p.first)) to (p.second + t * (q.second - p.second)))
                    }
                }
            }
            return out
        }

        fun polygonSignedArea(p: List<Pair<Float, Float>>): Float {
            var a = 0f
            for (i in p.indices) {
                val (x1, y1) = p[i]
                val (x2, y2) = p[(i + 1) % p.size]
                a += x1 * y2 - x2 * y1
            }
            return a / 2f
        }

        fun polygonArea(p: List<Pair<Float, Float>>): Float = if (p.size < 3) 0f else kotlin.math.abs(polygonSignedArea(p))
    }
}
