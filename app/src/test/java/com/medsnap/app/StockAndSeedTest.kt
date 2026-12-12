package com.medsnap.app

import com.medsnap.app.ai.image.ImageQuality
import com.medsnap.app.data.seed.SeedCsv
import com.medsnap.app.dataset.YoloFormat
import com.medsnap.app.domain.model.BBox
import com.medsnap.app.domain.model.MedicineForm
import com.medsnap.app.domain.model.MedicineKind
import com.medsnap.app.domain.stock.StockLedger
import com.medsnap.app.domain.stock.StockState
import com.medsnap.app.util.Fmt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StockAndSeedTest {
    @Test fun sellWithZeroStockGoesNegativeAndFlags() {
        val s = StockLedger.applySale(StockState(0, false), 20)
        assertEquals(-20L, s.quantity)
        assertTrue(s.needsStockEntry)
    }

    @Test fun stockInReconcilesNegative() {
        val s = StockLedger.applyStockIn(StockState(-20, true), 100)
        assertEquals(80L, s.quantity)
        assertFalse(s.needsStockEntry)
    }

    @Test fun partialStockInKeepsBadge() {
        val s = StockLedger.applyStockIn(StockState(-20, true), 10)
        assertEquals(-10L, s.quantity)
        assertTrue(s.needsStockEntry)
    }

    @Test fun rebuildFromMovements() {
        assertEquals(StockState(80, false), StockLedger.rebuild(listOf(100, -10, -10)))
        assertEquals(StockState(-5, true), StockLedger.rebuild(listOf(-5)))
    }

    @Test fun seedCsvParses() {
        val rows = SeedCsv.parse(
            listOf(
                "brand,generic,strength,form,kind,company,pieces_per_strip,strips_per_box,strip_price,unit_price,bangla_name,voice_aliases,price_verified",
                "Napa,Paracetamol,500 mg,TABLET,STRIP,Beximco,12,10,12.00,,নাপা,napa|nappa,false",
                "\"Napa, Syrup\",Paracetamol,120 mg/5 ml,SYRUP,UNIT,Beximco,,,,35,,,false",
            ),
        )
        assertEquals(2, rows.size)
        assertEquals(1200L, rows[0].stripPrice)
        assertEquals(listOf("napa", "nappa"), rows[0].voiceAliases)
        assertEquals("Napa, Syrup", rows[1].brand)
        assertEquals(MedicineForm.SYRUP, rows[1].form)
        assertEquals(MedicineKind.UNIT, rows[1].kind)
        assertEquals(3500L, rows[1].unitPrice)
        assertFalse(rows[1].priceVerified)
    }

    @Test fun moneyFormatting() {
        assertEquals("৳12.50", Fmt.taka(1250, false))
        assertEquals("৳১২.৫০", Fmt.taka(1250, true))
        assertEquals(1250L, Fmt.parseTaka("12.5"))
        assertEquals(1200L, Fmt.parseTaka("১২"))
        assertEquals(null, Fmt.parseTaka("abc"))
    }

    @Test fun yoloLabel() {
        assertEquals("0 0.500000 0.500000 0.200000 0.100000", YoloFormat.label(0, BBox(40f, 45f, 60f, 55f), 100, 100))
    }

    @Test fun blurAndGlare() {
        val flat = IntArray(100) { 128 }
        assertTrue(ImageQuality.isBlurry(flat, 10, 10))
        val checker = IntArray(100) { if ((it / 10 + it % 10) % 2 == 0) 0 else 255 }
        assertFalse(ImageQuality.isBlurry(checker, 10, 10))
        assertTrue(ImageQuality.hasGlare(IntArray(100) { 255 }))
        assertFalse(ImageQuality.hasGlare(flat))
    }
}

class SeedFileTest {
    @Test fun bundledSeedHasTheFullCatalog() {
        val f = listOf("src/main/assets/seed/medicines.csv", "app/src/main/assets/seed/medicines.csv").map { java.io.File(it) }.first { it.exists() }
        val rows = SeedCsv.parse(f.readLines(Charsets.UTF_8))
        assertTrue(rows.size >= 21_000)
        // The importer merges by (brand, strength, form): every row must be distinct or it would be lost.
        assertEquals(rows.size, rows.map { Triple(it.brand, it.strength, it.form) }.toSet().size)
        // A few dataset listings have no price ("Price Unavailable").
        assertTrue(rows.count { it.stripPrice > 0 || it.unitPrice > 0 } >= rows.size * 99 / 100)
        assertTrue(rows.none { it.priceVerified })
        assertTrue(rows.map { it.form }.toSet().size >= 6)
    }

    @Test fun everyTrainedStripLabelFindsItsMedicine() {
        val f = listOf("src/main/assets/seed/medicines.csv", "app/src/main/assets/seed/medicines.csv").map { java.io.File(it) }.first { it.exists() }
        val meds = SeedCsv.parse(f.readLines(Charsets.UTF_8)).mapIndexed { i, r ->
            com.medsnap.app.data.db.entities.MedicineEntity(id = i + 1L, brand = r.brand, strength = r.strength, form = r.form)
        }
        val labels = listOf("ace_500", "alcet_5", "duralax_5", "esonix_20", "napa_500", "napa_extra", "napa_rapid_500", "novogain", "pocket", "sergel_20", "tyclav_375")
        val model = com.medsnap.app.ai.count.ModelMeta("v3", 640, labels, 0.35f, 0.5f)
        val ids = com.medsnap.app.data.seed.TrainedStockSetup.trainedIds(model, meds)
        assertEquals(10, ids.size)
        val names = meds.filter { it.id in ids }.map { it.displayName }.toSet()
        assertTrue(names.toString(), "Tyclav 250 mg+125 mg" in names && "Napa Rapid 500 mg" in names && "Napa 500 mg" in names)
    }
}
