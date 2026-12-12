package com.medsnap.app

import com.medsnap.app.ai.count.Letterbox
import com.medsnap.app.ai.count.Nms
import com.medsnap.app.ai.count.YoloDecoder
import com.medsnap.app.ai.group.StripResolver
import com.medsnap.app.domain.flags.FlagEvaluator
import com.medsnap.app.domain.model.BBox
import com.medsnap.app.domain.model.DetClass
import com.medsnap.app.domain.model.Detection
import com.medsnap.app.domain.model.MedicineInfo
import com.medsnap.app.domain.model.MedicineKind
import com.medsnap.app.domain.model.RotatedBox
import com.medsnap.app.domain.model.SaleUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class OrientedBoxTest {
    private val tilt = (PI / 6).toFloat() // 30 degrees

    @Test fun containsFollowsTheTilt() {
        val r = RotatedBox(100f, 100f, 200f, 40f, tilt)
        assertTrue(r.contains(100f, 100f))
        // 80 px along the box's own long axis is inside; the same distance straight right is outside it.
        assertTrue(r.contains(100f + 80f * kotlin.math.cos(tilt), 100f + 80f * kotlin.math.sin(tilt)))
        assertFalse(r.contains(100f, 160f))
    }

    @Test fun iouOfTiltedBoxes() {
        val a = RotatedBox(0f, 0f, 100f, 50f, tilt)
        assertEquals(1f, a.iou(a), 1e-3f)
        assertEquals(0f, a.iou(RotatedBox(500f, 0f, 100f, 50f, tilt)), 1e-3f)
        // Half overlap along the long axis: 2500 / (5000 + 5000 - 2500) = 1/3.
        val b = RotatedBox(50f * kotlin.math.cos(tilt), 50f * kotlin.math.sin(tilt), 100f, 50f, tilt)
        assertEquals(1f / 3f, a.iou(b), 0.01f)
    }

    /** Pockets of a tilted strip: neighbours touch but do not overlap, so NMS keeps them all. */
    private fun tiltedPockets(n: Int, cx0: Float, cy0: Float, size: Float = 40f) = (0 until n).map { i ->
        val cx = cx0 + i * size * kotlin.math.cos(tilt)
        val cy = cy0 + i * size * kotlin.math.sin(tilt)
        val r = RotatedBox(cx, cy, size, size, tilt)
        Detection(DetClass.TABLET, r.bounds(), 0.8f, "pocket", r)
    }

    @Test fun nmsKeepsTouchingTiltedPockets() {
        val pockets = tiltedPockets(5, 200f, 200f)
        // Their upright boxes overlap a lot; the tilted ones don't.
        assertTrue(pockets[0].box.iou(pockets[1].box) > 0.05f)
        assertEquals(0f, pockets[0].obb!!.iou(pockets[1].obb!!), 0.01f)
        assertEquals(5, Nms.apply(pockets, 0.5f).size)
    }

    @Test fun tiltedStripCountsOnlyItsOwnPockets() {
        val strip = RotatedBox(200f + 80f * kotlin.math.cos(tilt), 200f + 80f * kotlin.math.sin(tilt), 200f, 40f, tilt)
        // A second strip right beside it (offset across the tilt) with 3 pockets of its own.
        val nx = -kotlin.math.sin(tilt) * 60f
        val ny = kotlin.math.cos(tilt) * 60f
        val other = tiltedPockets(3, 200f + nx, 200f + ny)
        val dets = listOf(Detection(DetClass.STRIP, strip.bounds(), 0.95f, "alcet_5", strip)) + tiltedPockets(5, 200f, 200f) + other
        val info = MedicineInfo(1, "Alcet", "5 mg", MedicineKind.STRIP, 10, 10, 4500, 0)
        val r = StripResolver(FlagEvaluator(), { if (it == "alcet_5") 1L else null }, { info }, setOf("alcet_5")).resolve(dets, emptyList())
        val line = r.lines.single()
        assertEquals(5, line.quantity)
        assertEquals(SaleUnit.PIECE, line.unit)
        assertEquals(3, r.leftoverDetections.size)
    }

    @Test fun decoderReadsAngle() {
        // [1, 4 + 2 classes + angle, 1]: one "pocket" at the centre, normalised, tilted 30 degrees.
        val out = floatArrayOf(0.5f, 0.5f, 0.1f, 0.05f, 0.0f, 0.9f, tilt)
        val dets = YoloDecoder.decode(out, intArrayOf(1, 7, 1), 2, 0.35f, Letterbox.compute(640, 640, 640), 640, 640, listOf("alcet_5", "pocket"), oriented = true)
        val d = dets.single()
        assertEquals("pocket", d.label)
        assertEquals(tilt, d.obb!!.angle, 1e-4f)
        assertEquals(64f, d.obb!!.w, 0.01f)
        assertEquals(320f, d.cx, 0.01f)
        assertTrue(d.box.width > 32f) // upright bounds of a tilted box are wider than its height
    }
}
