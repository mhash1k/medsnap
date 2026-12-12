package com.medsnap.app

import com.medsnap.app.ai.match.JaroWinkler
import com.medsnap.app.ai.match.MatchEntry
import com.medsnap.app.ai.match.MedicineMatcher
import com.medsnap.app.ai.match.PhoneticKey
import com.medsnap.app.ai.ocr.TextNormalizer
import com.medsnap.app.domain.flags.FlagEvaluator
import com.medsnap.app.domain.model.Flag
import com.medsnap.app.domain.model.MedicineKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicineMatcherTest {
    private val m = TestData.matcher()
    private val flags = FlagEvaluator()

    @Test fun jaroWinklerBasics() {
        assertEquals(1.0, JaroWinkler.similarity("NAPA", "NAPA"), 1e-9)
        assertTrue(JaroWinkler.similarity("MARTHA", "MARHTA") > 0.95)
        assertEquals(0.0, JaroWinkler.similarity("", "ABC"), 1e-9)
    }

    @Test fun normaliserFixesOcrSwapsOnlyInBrandWords() {
        assertEquals("SECLO", TextNormalizer.fixOcrSwaps("SECL0"))
        assertEquals("NAPA", TextNormalizer.fixOcrSwaps("NAPA"))
        assertEquals("500", TextNormalizer.fixOcrSwaps("500"))
        assertEquals(listOf("500MG"), TextNormalizer.strengths("Napa 500 mg").map { it.key })
        assertEquals("120MG", TextNormalizer.firstStrengthKey("120 mg/5 ml"))
    }

    @Test fun noiseLinesIgnored() {
        assertTrue(TextNormalizer.isNoise("Batch No: 2304"))
        assertTrue(TextNormalizer.isNoise("EXP 12/2027"))
        assertTrue(TextNormalizer.isNoise("Rx only"))
        assertTrue(TextNormalizer.isNoise("MRP Tk 12.00"))
        assertFalse(TextNormalizer.isNoise("Napa 500 mg"))
    }

    @Test fun exactBrandAndStrengthIsGreen() {
        val c = m.matchOcrBlock("NAPA 500 mg", "NAPA 500 mg Paracetamol BP Beximco")
        assertEquals(1L, c.first().id)
        assertEquals(Flag.GREEN, flags.nameFlag(c[0].score, c.getOrNull(1)?.score))
    }

    @Test fun ocrSwapStillMatches() {
        val c = m.matchOcrBlock("SECL0 20mg", "SECL0 20mg")
        assertEquals(2L, c.first().id)
        assertTrue(c.first().score >= 0.85)
    }

    @Test fun strengthPicksVariant() {
        assertEquals(6L, m.matchOcrBlock("Seclo 40 mg").first().id)
        assertEquals(2L, m.matchOcrBlock("Seclo 20 mg").first().id)
    }

    @Test fun brandWithoutStrengthAndTwoVariantsIsYellow() {
        val c = m.matchOcrBlock("SECLO")
        assertEquals(Flag.YELLOW, flags.nameFlag(c[0].score, c.getOrNull(1)?.score))
        assertTrue(c.size <= 3)
    }

    @Test fun garbageIsRed() {
        val c = m.matchOcrBlock("ZQXW VBNM")
        assertEquals(Flag.RED, flags.nameFlag(c.firstOrNull()?.score, null))
    }

    @Test fun searchBrandGenericBangla() {
        assertEquals(1L, m.search("nap").first())
        assertTrue(m.search("omeprazole").containsAll(listOf(2L, 6L)))
        assertTrue(m.search("সেকলো").contains(2L))
        assertTrue(m.search("fexx").contains(7L)) // fuzzy fallback
    }

    @Test fun phoneticKeys() {
        assertEquals(PhoneticKey.of("napa"), PhoneticKey.of("nappa"))
        assertEquals(PhoneticKey.of("seclo"), PhoneticKey.of("seklo"))
    }

    // ---- Specific brands and photos with several medicines ----

    private val wide = MedicineMatcher(
        TestData.entries + listOf(
            MatchEntry(20, "Napa Rapid", "500 mg", "Paracetamol", "Beximco", MedicineKind.STRIP),
            MatchEntry(21, "Sergel", "20 mg", "Esomeprazole", "Healthcare", MedicineKind.STRIP),
            MatchEntry(22, "Sergel", "40 mg", "Esomeprazole", "Healthcare", MedicineKind.STRIP),
            MatchEntry(23, "Paracetamol", "500 mg", "Paracetamol", "Square", MedicineKind.STRIP),
            MatchEntry(24, "Tyclav", "500 mg+125 mg", "Amoxicillin + Clavulanic Acid", "Beximco", MedicineKind.STRIP),
            MatchEntry(25, "Tyclav", "250 mg+125 mg", "Amoxicillin + Clavulanic Acid", "Beximco", MedicineKind.STRIP),
        ),
    )

    @Test fun longerBrandBeatsItsPrefix() {
        assertEquals(20L, wide.matchOcrBlock("Napa® Rapid Paracetamol 500 mg").first().id)
        assertEquals(5L, wide.matchOcrBlock("NAPA EXTRA 500 mg").first().id)
        // Plain Napa stays Napa.
        assertEquals(1L, wide.matchOcrBlock("Napa 500 mg").first().id)
    }

    @Test fun brandSplitOverTwoLines() {
        assertEquals(20L, wide.matchOcrLine("Napa®", "Rapid", "Napa® Rapid Paracetamol 500 mg", "")!!.candidates.first().id)
    }

    @Test fun garbledMultiWordBrand() {
        assertEquals(20L, wide.matchOcrLine("kNapa\"Rapfd", null, "MAN kNapa\"Rapfd Paracetamol 500 mg", "")!!.candidates.first().id)
    }

    @Test fun genericOnlyLineIsNotAName() {
        assertNull(wide.matchOcrLine("Paracetamol 500 mg", null, "Paracetamol 500 mg", ""))
        assertNull(wide.matchOcrLine("Esomeprazole USP", "20 mg", "Sergel Esomeprazole USP 20 mg", ""))
    }

    @Test fun strengthComesFromNearbyLines() {
        assertEquals(21L, wide.matchOcrLine("Sergel", "Esomeprazole USP", "Sergel Esomeprazole USP 20 mg", "")!!.candidates.first().id)
        assertEquals(22L, wide.matchOcrLine("Sergel", "Esomeprazole USP", "Sergel Esomeprazole USP 40 mg", "")!!.candidates.first().id)
    }

    @Test fun twoMedicinesInOneBlockGiveTwoNames() {
        // ML Kit returned these lines as one block in a real photo; the Napa Rapid print next to it has its strength.
        val lines = listOf("Sergel", "Esomeprazole USP", "20 mg", "Mig, Lic. Mig, Lic. No, 379 &119", "MAN", "kNapa\"Rapfd", "Paracetamol 500 mg")
        val full = lines.joinToString(" ")
        val ids = lines.indices.mapNotNull { i ->
            val ctx = lines.subList(maxOf(0, i - 1), minOf(lines.size, i + 4)).joinToString(" ")
            wide.matchOcrLine(lines[i], lines.getOrNull(i + 1), ctx, full)?.candidates?.firstOrNull()?.id
        }.toSet()
        assertEquals(setOf(21L, 20L), ids)
    }

    @Test fun strayPrintIsNotAMedicine() {
        val full = "Napa Paracetamol 500 mg BEXIMCO PHARMA Mfg. Lic. No. 379 & 119"
        // Two-letter scraps and short voice aliases ("es" for Ace).
        assertNull(wide.matchOcrLine("eS", null, "eS 500 mg", full))
        // The end of "PARACETAMOL" is not a brand.
        assertNull(wide.matchOcrLine("cetamol", null, "cetamol 500 mg", full))
        // A brand-like word with no matching strength nearby: Seclo needs 20 or 40 mg, the strip says 500 mg.
        assertNull(wide.matchOcrLine("Secl", null, "Secl Paracetamol 500 mg", full))
    }

    @Test fun exactBrandWithoutStrengthIsUnconfirmed() {
        val m = wide.matchOcrLine("Napa®", null, "Napa® BEXIMCO", "Napa BEXIMCO PHARMA")!!
        assertEquals(1L, m.candidates.first().id)
        assertFalse(m.confirmed)
        assertTrue(wide.matchOcrLine("Napa", null, "Napa Paracetamol 500 mg", "")!!.confirmed)
    }

    @Test fun brandMissingFromTheListIsReported() {
        val lines = listOf("Gefomag", "Magnesium Glycerophosphate BP 1 g", "Gefomag®", "NAVANA PHARMA", "Napa®", "Paracetamol 500 mg",
            "Napa", "WITH ACTIZORB TECHNOLOGY", "WITH ACTIZORB TECHNOLOGY", "Opsonin", "Random")
        assertEquals(listOf("Gefomag"), wide.unknownNames(lines, matchedLines = listOf("Napa®", "Napa")))
    }

    @Test fun combinationNeedsEveryStrength() {
        val ctx = "Tyclav 375 Amoxicillin 250 mg and Clavulanic Acid 125 mg"
        assertEquals(25L, wide.matchOcrLine("Tyclav®", null, ctx, ctx)!!.candidates.first().id)
        // Only the shared 125 mg readable, but the pack's "375" = 250 + 125.
        val partial = "Tyclav 375 Clavulanic Acid 125 mg"
        assertEquals(25L, wide.matchOcrLine("Tyclav® 375", null, partial, partial)!!.candidates.first().id)
        // No mg at all: the total alone decides.
        assertEquals(25L, wide.matchOcrLine("Tyclav® 375", null, "Tyclav® 375", "Tyclav 375 BEXIMCO")!!.candidates.first().id)
        val five = "Tyclav 625 Amoxicillin 500 mg Clavulanic Acid 125 mg"
        assertEquals(24L, wide.matchOcrLine("Tyclav®", null, five, five)!!.candidates.first().id)
    }
}
