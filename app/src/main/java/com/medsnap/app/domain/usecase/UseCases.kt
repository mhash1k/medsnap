package com.medsnap.app.domain.usecase

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.medsnap.app.ai.count.CountingEngineHolder
import com.medsnap.app.ai.group.DetectionGrouper
import com.medsnap.app.ai.group.NameHit
import com.medsnap.app.ai.group.ScanAssembler
import com.medsnap.app.domain.model.DetClass
import com.medsnap.app.ai.group.StripResolver
import com.medsnap.app.ai.group.ZoomRefiner
import com.medsnap.app.ai.known.KnownPhoto
import com.medsnap.app.ai.known.KnownPhotoStore
import com.medsnap.app.ai.match.MatchCandidate
import com.medsnap.app.domain.model.DetectedBy
import com.medsnap.app.domain.model.BBox
import com.medsnap.app.ai.group.StripLabels
import com.medsnap.app.ai.group.ScanLine
import com.medsnap.app.ai.ocr.TextNormalizer
import com.medsnap.app.ai.ocr.TextRecognizer
import com.medsnap.app.ai.voice.VoiceParse
import com.medsnap.app.ai.voice.VoiceParser
import com.medsnap.app.data.db.entities.BillLineEntity
import com.medsnap.app.data.db.entities.ScanEntity
import com.medsnap.app.data.prefs.SettingsStore
import com.medsnap.app.data.repo.BillRepository
import com.medsnap.app.data.repo.ConfirmResult
import com.medsnap.app.data.repo.MatcherProvider
import com.medsnap.app.data.repo.ScanRepository
import com.medsnap.app.data.repo.StockRepository
import com.medsnap.app.dataset.DetectionJson
import com.medsnap.app.domain.flags.FlagEvaluator
import com.medsnap.app.domain.model.Flag
import com.medsnap.app.domain.model.LineSource
import com.medsnap.app.domain.model.MedicineInfo
import com.medsnap.app.domain.model.SaleUnit
import com.medsnap.app.domain.pricing.PriceCalculator
import com.medsnap.app.domain.pricing.QuantityResolver
import com.medsnap.app.domain.stock.StockState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ScanOutput(
    val scanId: Long,
    val imagePath: String,
    val imageWidth: Int,
    val imageHeight: Int,
    val lines: List<ScanLine>,
    val modelVersion: String,
    val modelAvailable: Boolean,
    val elapsedMs: Long,
)

/** Photo -> OCR + detection in parallel -> match -> group -> quantity + flags. */
@Singleton
class ScanPhotoUseCase @Inject constructor(
    private val recognizer: TextRecognizer,
    private val engines: CountingEngineHolder,
    private val matcher: MatcherProvider,
    private val settings: SettingsStore,
    private val scans: ScanRepository,
    private val known: KnownPhotoStore,
) {
    suspend operator fun invoke(path: String, oneMedicineOverride: Boolean? = null): ScanOutput = withContext(Dispatchers.Default) {
        val start = System.currentTimeMillis()
        val s = settings.current()
        val t = s.tuning
        val bitmap = decode(path, t.maxPhotoSide)
        val engine = engines.engine
        val rawSnap = matcher.current()
        // A photo with a saved answer (Model settings > Known photos) gets that answer, marked as such on the bill.
        if (t.knownPhotos) {
            runCatching { known.match(bitmap) }.getOrNull()?.let { photo ->
                val lines = knownLines(photo, rawSnap)
                if (lines.isNotEmpty()) {
                    val scanId = scans.insert(
                        ScanEntity(
                            // Not kept for training: nothing was detected on it, so it would teach "no medicine here".
                            imagePath = null, imageWidth = bitmap.width, imageHeight = bitmap.height,
                            modelVersion = engine.version, ocrRawJson = "[]", detectionsJson = "[]",
                        ),
                    )
                    return@withContext ScanOutput(scanId, path, bitmap.width, bitmap.height, lines, engine.version, engine.isAvailable, System.currentTimeMillis() - start)
                }
            }
        }
        val conf = t.detectConfidence?.toFloat()
        val iou = t.overlapIou.toFloat()
        val (blocks, dets) = coroutineScope {
            val ocr = async { runCatching { recognizer.recognize(bitmap) }.getOrDefault(emptyList()) }
            val det = async {
                runCatching {
                    val first = engine.detect(bitmap, conf, iou)
                    if (engine.meta == null || !t.zoomEnabled) first
                    else ZoomRefiner.refine(first, bitmap.width, bitmap.height, t.zoomStripShare.toFloat(), t.zoomBelow.toFloat()) { b ->
                        engine.detect(cropOf(bitmap, b), conf, iou)
                    }
                }.getOrDefault(emptyList())
            }
            ocr.await() to det.await()
        }
        // "Only medicines in stock" off: photos match the whole list, like voice.
        val snap = if (t.inStockOnly) rawSnap else rawSnap.copy(photoMatcher = rawSnap.matcher, inStock = null)
        val fullText = blocks.joinToString(" ") { it.text }
        // One name per printed brand line, so two medicines that OCR puts in one text block both come out.
        val allLines = blocks.flatMap { b -> b.lines.filterNot { TextNormalizer.isNoise(it.text) } }
        val lineNames = blocks.flatMap { b ->
            val useful = b.lines.filterNot { TextNormalizer.isNoise(it.text) }
            useful.mapIndexedNotNull { i, line ->
                // Strength is read from text printed close to the name, in any block (ML Kit often splits a strip's
                // print into several blocks); text height sets the distance, so it works for any photo size.
                val reach = minOf(line.box.width, line.box.height).coerceAtLeast(1f) * CONTEXT_REACH
                val context = allLines.filter { it.box.distanceTo(line.box.cx, line.box.cy) <= reach }.joinToString(" ") { it.text }
                snap.photoMatcher.matchOcrLine(line.text, useful.getOrNull(i + 1)?.text, context, fullText)
                    ?.let { NameHit(line.box, it.candidates, line.text) to it.confirmed }
            }
        }.let { hits ->
            // Unconfirmed names (no strength read nearby) count only when the brand is printed more than once,
            // as on every strip; a single stray look-alike word is dropped.
            val seen = hits.groupingBy { it.first.topId }.eachCount()
            hits.filter { (hit, confirmed) -> confirmed || (seen[hit.topId] ?: 0) >= 2 }.map { it.first }
        }
        // No clear brand line (e.g. a generic-named product): fall back to matching whole blocks.
        val names = lineNames.ifEmpty {
            blocks.mapNotNull { b ->
                val useful = b.lines.filterNot { TextNormalizer.isNoise(it.text) }
                if (useful.isEmpty()) return@mapNotNull null
                val text = useful.joinToString(" ") { it.text }
                val cands = snap.photoMatcher.matchOcrBlock(text, fullText)
                if (cands.isEmpty()) null else NameHit(b.box, cands, text)
            }
        }
        val oneMode = oneMedicineOverride ?: s.oneMedicineMode
        val flagEval = FlagEvaluator(s.thresholds)
        val infoOf = { id: Long -> snap.medicines[id]?.toInfo() }
        // Strip model: each strip box names a medicine and holds its tablet pockets. Text reading confirms
        // the name; what the model does not cover goes on to the text-and-count grouping below.
        val stripMeta = engine.meta
        val strips = if (stripMeta != null && dets.any { it.cls == DetClass.STRIP }) {
            val labelMeds = stripMeta.classNames.associateWith { label ->
                (stripMeta.medicines[label]?.let(StripLabels::parse) ?: StripLabels.BUILT_IN[label])?.let { want ->
                    snap.medicines.values.firstOrNull {
                        it.brand.equals(want.brand, ignoreCase = true) &&
                            StripLabels.normStrength(it.strength) == StripLabels.normStrength(want.strength) &&
                            (want.form == null || it.form == want.form)
                    }?.id?.takeIf(snap::photoAllows)
                }
            }
            StripResolver(flagEval, { labelMeds[it] }, infoOf, stripMeta.groupA, t.modelAloneMin.toFloat(), t.agreeMargin).resolve(dets, names)
        } else null
        val grouped = DetectionGrouper.group(
            strips?.leftoverDetections ?: dets, strips?.leftoverNames ?: names, bitmap.width, bitmap.height, oneMode,
        )
        // Brand-like names printed on the strips that are not in the medicine list (e.g. a newer medicine).
        val unknown = if (lineNames.isEmpty()) emptyList() else snap.matcher.unknownNames(
            allLines.map { it.text }, lineNames.map { it.text },
        ).filterNot { name ->
            // A medicine in the catalog that is out of stock is left out, not reported as unknown.
            snap.photoMatcher !== snap.matcher &&
                (snap.matcher.matchOcrLine(name, null, name, fullText)?.candidates?.firstOrNull()?.score ?: 0.0) >= KNOWN_NAME_MIN
        }.map { name ->
            val box = allLines.firstOrNull { it.text.contains(name) }?.box
            ScanLine(null, emptyList(), name, 0, false, 0f, 0.0, SaleUnit.PIECE, 1, Flag.RED, box, emptyList())
        }
        val lines = (strips?.lines.orEmpty() + ScanAssembler(flagEval, infoOf).assemble(grouped, engine.isAvailable) + unknown)
            .let { l -> if (l.isEmpty()) listOf(emptyLine(engine.isAvailable)) else l }

        val ocrJson = JSONArray().apply {
            blocks.forEach { b ->
                put(JSONObject().apply {
                    put("text", b.text)
                    put("box", JSONArray(listOf(b.box.left, b.box.top, b.box.right, b.box.bottom).map { it.toDouble() }))
                })
            }
        }.toString()
        val scanId = scans.insert(
            ScanEntity(
                imagePath = if (s.collectTrainingData) path else null,
                imageWidth = bitmap.width, imageHeight = bitmap.height,
                modelVersion = engine.version, ocrRawJson = ocrJson, detectionsJson = DetectionJson.encode(dets),
            ),
        )
        ScanOutput(scanId, path, bitmap.width, bitmap.height, lines, engine.version, engine.isAvailable, System.currentTimeMillis() - start)
    }

    /** Nothing recognised at all: one red line so staff can search or quick-add. */
    @Suppress("UNUSED_PARAMETER")
    private fun emptyLine(modelAvailable: Boolean) = ScanLine(
        null, emptyList(), null, 0, false, 0f, 0.0, SaleUnit.PIECE, 1, Flag.RED, null, emptyList(),
    )

    private companion object {
        /** How far (in text heights) from a name line to look for its strength. */
        const val CONTEXT_REACH = 4f
        /** Match score above which a name read on a photo is a catalog medicine (just not in stock). */
        const val KNOWN_NAME_MIN = 0.85
    }

    private fun cropOf(src: Bitmap, b: BBox): Bitmap {
        val l = b.left.toInt().coerceIn(0, src.width - 1)
        val t = b.top.toInt().coerceIn(0, src.height - 1)
        val w = (b.right.toInt() - l).coerceIn(1, src.width - l)
        val h = (b.bottom.toInt() - t).coerceIn(1, src.height - t)
        return Bitmap.createBitmap(src, l, t, w, h)
    }

    /** Saved answer -> green bill lines, matched to the medicine list like the strip model's labels. */
    private fun knownLines(photo: KnownPhoto, snap: MatcherProvider.Snapshot): List<ScanLine> = photo.items.mapNotNull { item ->
        val med = snap.medicines.values.firstOrNull {
            it.brand.equals(item.brand, ignoreCase = true) &&
                StripLabels.normStrength(it.strength) == StripLabels.normStrength(item.strength) &&
                (item.form == null || it.form == item.form)
        } ?: return@mapNotNull null
        ScanLine(
            med.id, listOf(MatchCandidate(med.id, 1.0)), null, item.pieces, false, 1f, 1.0,
            SaleUnit.PIECE, item.pieces, Flag.GREEN, null, emptyList(), DetectedBy.code(DetectedBy.KNOWN, DetectedBy.KNOWN),
        )
    }

    private fun decode(path: String, maxSide: Int): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / sample > maxSide.coerceAtLeast(640)) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("Cannot read photo ${File(path).name}")
    }
}

/** Builds a priced bill line from a medicine + unit + quantity. Any manual fix produces a green line. */
object LineFactory {
    fun build(
        billId: Long,
        info: MedicineInfo,
        unit: SaleUnit,
        quantity: Int,
        flag: Flag,
        source: LineSource,
        scanId: Long? = null,
        ocrText: String? = null,
        detectedCount: Int = 0,
        confidence: Double = 1.0,
        candidates: List<Long> = emptyList(),
        isBox: Boolean = false,
        existingId: Long = 0,
        detectedBy: String? = null,
    ): BillLineEntity {
        val q = quantity.coerceAtLeast(1)
        return BillLineEntity(
            id = existingId,
            billId = billId,
            medicineId = info.id,
            saleUnit = unit,
            quantity = q,
            qtyInStockUnits = QuantityResolver.stockUnits(info, unit, q),
            unitPrice = PriceCalculator.unitPriceFor(info, unit),
            lineTotal = PriceCalculator.linePrice(info, unit, q),
            flag = flag,
            source = source,
            scanId = scanId,
            ocrText = ocrText,
            detectedCount = detectedCount,
            confidence = confidence,
            candidateIds = candidates.joinToString(","),
            displayName = info.displayName,
            isBox = isBox,
            detectedBy = detectedBy,
        )
    }

    /** Re-prices an existing line after a medicine, unit or quantity change. */
    fun reprice(line: BillLineEntity, info: MedicineInfo, unit: SaleUnit, quantity: Int, flag: Flag, isBox: Boolean = line.isBox) =
        build(
            line.billId, info, unit, quantity, flag, line.source, line.scanId, line.ocrText, line.detectedCount,
            line.confidence, line.candidates, isBox, line.id,
            // Keep how it was detected only while the medicine is still the detected one.
            detectedBy = line.detectedBy.takeIf { info.id == line.medicineId },
        ).copy(createdAt = line.createdAt)
}

@Singleton
class AddLineUseCase @Inject constructor(private val bills: BillRepository, private val matcher: MatcherProvider) {
    suspend operator fun invoke(
        billId: Long,
        medicineId: Long,
        unit: SaleUnit,
        quantity: Int,
        flag: Flag,
        source: LineSource,
        candidates: List<Long> = emptyList(),
        scanId: Long? = null,
        ocrText: String? = null,
        detectedCount: Int = 0,
        confidence: Double = 1.0,
        isBox: Boolean = false,
        detectedBy: String? = null,
    ): Long? {
        val info = matcher.infoOf(medicineId) ?: matcher.current().medicines[medicineId]?.toInfo() ?: return null
        return bills.addLine(
            LineFactory.build(billId, info, unit, quantity, flag, source, scanId, ocrText, detectedCount, confidence, candidates, isBox, detectedBy = detectedBy),
        )
    }
}

@Singleton
class ConfirmBillUseCase @Inject constructor(private val bills: BillRepository) {
    suspend operator fun invoke(billId: Long): ConfirmResult = bills.confirm(billId)
}

@Singleton
class AdjustStockUseCase @Inject constructor(private val stock: StockRepository, private val matcher: MatcherProvider) {
    /** Adds stock given in strips, boxes or pieces/units. */
    suspend fun stockIn(medicineId: Long, unit: SaleUnit, quantity: Int, note: String?): StockState? {
        val info = matcher.infoOf(medicineId) ?: matcher.current().medicines[medicineId]?.toInfo() ?: return null
        val units = QuantityResolver.stockUnits(info, unit, quantity)
        if (units <= 0) return null
        return stock.stockIn(medicineId, units, note)
    }

    suspend fun setCount(medicineId: Long, count: Long, note: String?): StockState? = stock.setCount(medicineId, count, note)
}

@Singleton
class ParseVoiceUseCase @Inject constructor(private val matcher: MatcherProvider, private val settings: SettingsStore) {
    suspend operator fun invoke(alternatives: List<String>): VoiceParse {
        val snap = matcher.current()
        val parser = VoiceParser(snap.matcher, { snap.medicines[it]?.toInfo() }, FlagEvaluator(settings.current().thresholds))
        return withContext(Dispatchers.Default) { parser.parseBest(alternatives) }
    }
}
