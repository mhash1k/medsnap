package com.medsnap.app

import com.medsnap.app.ai.count.Letterbox
import com.medsnap.app.ai.count.YoloDecoder
import com.medsnap.app.ai.group.NameHit
import com.medsnap.app.ai.group.StripLabels
import com.medsnap.app.ai.group.StripResolver
import com.medsnap.app.ai.match.MatchCandidate
import com.medsnap.app.domain.flags.FlagEvaluator
import com.medsnap.app.domain.model.BBox
import com.medsnap.app.domain.model.DetClass
import com.medsnap.app.domain.model.Detection
import com.medsnap.app.domain.model.Flag
import com.medsnap.app.domain.model.MedicineForm
import com.medsnap.app.domain.model.MedicineInfo
import com.medsnap.app.domain.model.MedicineKind
import com.medsnap.app.domain.model.SaleUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StripResolverTest {
    // 1 Alcet 5 (10/strip, pockets trained), 2 Napa 500 (12/strip, whole strips only), 3 Napa Rapid, 4 Tyclav (6/strip)
    private val infos = mapOf(
        1L to MedicineInfo(1, "Alcet", "5 mg", MedicineKind.STRIP, 10, 10, 4500, 0),
        2L to MedicineInfo(2, "Napa", "500 mg", MedicineKind.STRIP, 12, 10, 1440, 0),
        3L to MedicineInfo(3, "Napa Rapid", "500 mg", MedicineKind.STRIP, 10, 10, 1300, 0),
        4L to MedicineInfo(4, "Tyclav", "250 mg+125 mg", MedicineKind.STRIP, 6, 3, 15000, 0),
    )
    private val labels = mapOf("alcet_5" to 1L, "napa_500" to 2L, "napa_extra" to null, "tyclav_375" to 4L)
    private val resolver = StripResolver(FlagEvaluator(), { labels[it] }, { infos[it] }, groupA = setOf("alcet_5", "tyclav_375"))

    private fun strip(label: String, l: Float, t: Float, r: Float, b: Float, conf: Float = 0.85f) =
        Detection(DetClass.STRIP, BBox(l, t, r, b), conf, label)
    private fun pockets(n: Int, x: Float, y: Float) = (0 until n).map { i ->
        Detection(DetClass.TABLET, BBox(x + i * 30f, y, x + i * 30f + 25f, y + 25f), 0.9f, "pocket")
    }
    private fun text(id: Long, x: Float, y: Float, score: Double = 0.95) =
        NameHit(BBox(x, y, x + 60f, y + 15f), listOf(MatchCandidate(id, score)), "name$id")

    @Test fun cutPieceCountsItsPockets() {
        val dets = listOf(strip("alcet_5", 0f, 0f, 130f, 40f)) + pockets(4, 5f, 5f)
        val r = resolver.resolve(dets, listOf(text(1, 10f, 10f)))
        val line = r.lines.single()
        assertEquals(1L, line.medicineId)
        assertEquals(SaleUnit.PIECE, line.unit)
        assertEquals(4, line.quantity)
        assertEquals(Flag.GREEN, line.flag)
        assertEquals("MT|A", line.detectedBy)
        assertTrue(r.leftoverNames.isEmpty())
    }

    @Test fun fullStripOfPockets() {
        val dets = listOf(strip("alcet_5", 0f, 0f, 320f, 40f)) + pockets(10, 5f, 5f)
        val line = resolver.resolve(dets, listOf(text(1, 10f, 10f))).lines.single()
        assertEquals(SaleUnit.STRIP, line.unit)
        assertEquals(1, line.quantity)
    }

    @Test fun groupBStripIsOneWholeStrip() {
        val line = resolver.resolve(listOf(strip("napa_500", 0f, 0f, 300f, 80f)), listOf(text(2, 20f, 20f))).lines.single()
        assertEquals(2L, line.medicineId)
        assertEquals(SaleUnit.STRIP, line.unit)
        assertEquals(1, line.quantity)
        assertEquals(Flag.GREEN, line.flag)
        assertEquals("MT|B", line.detectedBy)
    }

    @Test fun twoStripsOfOneMedicineAddUp() {
        val dets = listOf(strip("napa_500", 0f, 0f, 300f, 80f), strip("napa_500", 0f, 200f, 300f, 280f))
        val line = resolver.resolve(dets, listOf(text(2, 20f, 20f), text(2, 20f, 220f))).lines.single()
        assertEquals(SaleUnit.STRIP, line.unit)
        assertEquals(2, line.quantity)
    }

    @Test fun textBeatsTheModelWhenTheyDisagree() {
        // The model calls a Napa Rapid strip napa_500; the text on it says Napa Rapid.
        val line = resolver.resolve(listOf(strip("napa_500", 0f, 0f, 300f, 80f, 0.8f)), listOf(text(3, 20f, 20f))).lines.single()
        assertEquals(3L, line.medicineId)
        assertEquals(Flag.YELLOW, line.flag)
        assertEquals("TM|B", line.detectedBy)
        assertTrue(line.candidates.any { it.id == 2L })
    }

    @Test fun modelAloneNeedsSomeConfidence() {
        val unsure = resolver.resolve(listOf(strip("tyclav_375", 0f, 0f, 200f, 60f, 0.42f)) + pockets(3, 5f, 5f), emptyList()).lines.single()
        assertNull(unsure.medicineId)
        assertEquals(Flag.RED, unsure.flag)
        assertEquals(4L, unsure.candidates.first().id)
        // A tilted or upside-down piece whose text cannot be read still goes on the bill (group photo: 0.87).
        val sure = resolver.resolve(listOf(strip("tyclav_375", 0f, 0f, 200f, 60f, 0.87f)) + pockets(3, 5f, 5f), emptyList()).lines.single()
        assertEquals(4L, sure.medicineId)
        assertEquals(3, sure.quantity)
        assertEquals(Flag.YELLOW, sure.flag)
        assertEquals("M|A", sure.detectedBy)
    }

    @Test fun neighbourTextDoesNotRenameAStrip() {
        // Group photo: Alcet overlaps the Tyclav piece, and Tyclav's text lies inside Alcet's box edge.
        val dets = listOf(strip("alcet_5", 0f, 0f, 300f, 100f, 0.9f), strip("tyclav_375", 250f, 50f, 500f, 200f, 0.88f)) +
            pockets(4, 5f, 5f) + pockets(2, 380f, 150f)
        val r = resolver.resolve(dets, listOf(text(4, 260f, 80f), text(4, 400f, 160f)))
        assertEquals(setOf(1L, 4L), r.lines.map { it.medicineId }.toSet())
        assertEquals(4, r.lines.single { it.medicineId == 1L }.quantity)
        assertEquals(2, r.lines.single { it.medicineId == 4L }.quantity)
    }

    @Test fun textAndPocketsOutsideStripsAreLeftForTheOldPath() {
        val dets = listOf(strip("alcet_5", 0f, 0f, 130f, 40f)) + pockets(4, 5f, 5f) + pockets(2, 800f, 800f)
        val r = resolver.resolve(dets, listOf(text(1, 10f, 10f), text(3, 900f, 900f), text(1, 600f, 600f)))
        assertEquals(2, r.leftoverDetections.size)
        // Napa Rapid elsewhere stays; a second Alcet text hit is not counted twice.
        assertEquals(listOf(3L), r.leftoverNames.map { it.topId })
    }

    @Test fun labelSpecFromMeta() {
        val m = StripLabels.parse("Duralax|5 mg|TABLET")!!
        assertEquals("Duralax", m.brand)
        assertEquals(MedicineForm.TABLET, m.form)
        assertEquals(StripLabels.normStrength("250 mg+125 mg"), StripLabels.normStrength("250mg + 125mg"))
    }

    @Test fun decoderUsesModelClassNames() {
        // [1, 4 + 3, 2] channels-first, boxes normalised: anchor 0 = strip "alcet_5", anchor 1 = "pocket".
        val names = listOf("ace_500", "alcet_5", "pocket")
        val out = floatArrayOf(
            0.5f, 0.2f, // cx
            0.5f, 0.2f, // cy
            0.4f, 0.05f, // w
            0.2f, 0.05f, // h
            0.0f, 0.0f, // ace_500
            0.9f, 0.0f, // alcet_5
            0.0f, 0.8f, // pocket
        )
        val dets = YoloDecoder.decode(out, intArrayOf(1, 7, 2), 3, 0.35f, Letterbox.compute(640, 640, 640), 640, 640, names)
        assertEquals(DetClass.STRIP, dets[0].cls)
        assertEquals("alcet_5", dets[0].label)
        assertEquals(DetClass.TABLET, dets[1].cls)
        assertEquals("pocket", dets[1].label)
    }

    @Test fun modelSettlesACloseTextMatch() {
        // Text reads "Tyclav" but not which strength: Tyclav 500 (id 5) on top, 250 (id 4, the model's pick) close behind.
        val hit = NameHit(BBox(10f, 10f, 70f, 25f), listOf(MatchCandidate(5, 0.90), MatchCandidate(4, 0.85)), "Tyclav")
        val line = resolver.resolve(listOf(strip("tyclav_375", 0f, 0f, 200f, 60f)), listOf(hit)).lines.single()
        assertEquals(4L, line.medicineId)
        assertEquals("MT|A0", line.detectedBy)
    }
}
