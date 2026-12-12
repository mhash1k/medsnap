package com.medsnap.app

import com.medsnap.app.ai.group.ZoomRefiner
import com.medsnap.app.domain.model.BBox
import com.medsnap.app.domain.model.DetClass
import com.medsnap.app.domain.model.Detection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomRefinerTest {
    private fun strip(l: Float, t: Float, r: Float, b: Float, label: String, c: Float = 0.9f) =
        Detection(DetClass.STRIP, BBox(l, t, r, b), c, label)
    private fun pocket(x: Float, y: Float, s: Float = 20f, c: Float = 0.8f) =
        Detection(DetClass.TABLET, BBox(x - s / 2, y - s / 2, x + s / 2, y + s / 2), c, "pocket")

    @Test
    fun smallStripGetsPocketsFromItsCloseUp() = runBlocking {
        // Two small strips in a 2000x2000 photo; first look found one pocket in A, none in B.
        val a = strip(100f, 100f, 400f, 300f, "alcet_5")
        val b = strip(1200f, 1200f, 1500f, 1400f, "esonix_20")
        val first = listOf(a, b, pocket(150f, 150f))
        val crops = mutableListOf<BBox>()
        val out = ZoomRefiner.refine(first, 2000, 2000) { crop ->
            crops += crop
            // The close-up sees every pocket, in crop coordinates, plus one belonging to nobody.
            val all = if (crop.contains(250f, 200f)) listOf(150f to 150f, 250f to 150f, 350f to 150f, 150f to 250f)
            else listOf(1250f to 1250f, 1350f to 1250f)
            all.map { (x, y) -> pocket(x - crop.left, y - crop.top) } + pocket(5f, 5f)
        }
        assertEquals(2, crops.size)
        val pockets = out.filter { it.cls.isPiece }
        assertEquals(4, pockets.count { ZoomRefiner.owner(it, listOf(a, b)) === a })
        assertEquals(2, pockets.count { ZoomRefiner.owner(it, listOf(a, b)) === b })
    }

    @Test
    fun duplicateStripsAreLookedAtOnce() = runBlocking {
        val s1 = strip(100f, 100f, 400f, 300f, "tyclav_375", 0.78f)
        val s2 = strip(120f, 110f, 410f, 310f, "tyclav_375", 0.65f)
        var calls = 0
        ZoomRefiner.refine(listOf(s1, s2), 2000, 2000) { calls++; emptyList() }
        assertEquals(1, calls)
    }

    @Test
    fun closeUpIsLeftAlone() = runBlocking {
        val big = strip(100f, 100f, 1900f, 900f, "novogain")
        var calls = 0
        val first = listOf(big, pocket(500f, 500f, 200f))
        val out = ZoomRefiner.refine(first, 2000, 2000) { calls++; emptyList() }
        assertEquals(0, calls)
        assertEquals(first, out)
    }

    @Test
    fun emptyCloseUpKeepsFirstLook() = runBlocking {
        val a = strip(100f, 100f, 400f, 300f, "alcet_5")
        val first = listOf(a, pocket(150f, 150f), pocket(250f, 150f))
        val out = ZoomRefiner.refine(first, 2000, 2000) { emptyList() }
        assertEquals(2, out.count { it.cls.isPiece })
    }
}
