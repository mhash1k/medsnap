package com.medsnap.app.ai.group

import com.medsnap.app.ai.match.MatchCandidate
import com.medsnap.app.domain.flags.FlagEvaluator
import com.medsnap.app.domain.model.BBox
import com.medsnap.app.domain.model.DetClass
import com.medsnap.app.domain.model.DetectedBy
import com.medsnap.app.domain.model.Detection
import com.medsnap.app.domain.model.Flag
import com.medsnap.app.domain.model.MedicineForm
import com.medsnap.app.domain.model.MedicineInfo
import com.medsnap.app.domain.model.MedicineKind
import com.medsnap.app.domain.model.SaleUnit
import com.medsnap.app.domain.pricing.QuantityResolver
import kotlin.math.max

/** Which medicine in the list a strip-model label means. */
data class StripMedicine(val brand: String, val strength: String, val form: MedicineForm?)

object StripLabels {
    /** Labels used in the MedSnap strip dataset (ml/train_strips_colab.ipynb). model_meta.json can add or override. */
    val BUILT_IN: Map<String, StripMedicine> = mapOf(
        "tyclav_375" to StripMedicine("Tyclav", "250 mg+125 mg", MedicineForm.TABLET),
        "napa_rapid_500" to StripMedicine("Napa Rapid", "500 mg", MedicineForm.TABLET),
        "novogain" to StripMedicine("Novogain", "", MedicineForm.CAPSULE),
        "esonix_20" to StripMedicine("Esonix", "20 mg", MedicineForm.CAPSULE),
        "alcet_5" to StripMedicine("Alcet", "5 mg", MedicineForm.TABLET),
        "napa_500" to StripMedicine("Napa", "500 mg", MedicineForm.TABLET),
        "napa_extra" to StripMedicine("Napa Extra", "500 mg+65 mg", MedicineForm.TABLET),
        "ace_500" to StripMedicine("Ace", "500 mg", MedicineForm.TABLET),
        "seclo_20" to StripMedicine("Seclo", "20 mg", MedicineForm.CAPSULE),
        "sergel_20" to StripMedicine("Sergel", "20 mg", MedicineForm.CAPSULE),
        "maxpro_20" to StripMedicine("Maxpro", "20 mg", MedicineForm.TABLET),
        "pantonix_20" to StripMedicine("Pantonix", "20 mg", MedicineForm.TABLET),
        "fexo_120" to StripMedicine("Fexo", "120 mg", MedicineForm.TABLET),
        "monas_10" to StripMedicine("Monas", "10 mg", MedicineForm.TABLET),
        "alatrol_10" to StripMedicine("Alatrol", "10 mg", MedicineForm.TABLET),
        "duralax_5" to StripMedicine("Duralax", "5 mg", MedicineForm.TABLET),
    )

    /** "Brand|strength|FORM" from model_meta.json. */
    fun parse(spec: String): StripMedicine? {
        val p = spec.split('|')
        if (p.isEmpty() || p[0].isBlank()) return null
        return StripMedicine(p[0].trim(), p.getOrElse(1) { "" }.trim(), p.getOrNull(2)?.let { f -> MedicineForm.entries.firstOrNull { it.name.equals(f.trim(), true) } })
    }

    fun normStrength(s: String): String = s.lowercase().replace(" ", "")
}

/**
 * Turns strip-model detections into scan lines. Each strip box is one medicine piece; its tablets are the pocket
 * boxes inside it (or one whole strip when its pockets were not trained). A name from the model is trusted only
 * when the text read on that strip agrees, or when nothing was read there; when the text names a different medicine
 * (that is not a neighbouring strip's), the text wins. Strips of the same medicine are added up into one line.
 */
class StripResolver(
    private val flags: FlagEvaluator,
    private val medicineFor: (String) -> Long?,
    private val infoOf: (Long) -> MedicineInfo?,
    private val groupA: Set<String>,
    private val modelAloneMin: Float = MODEL_ALONE_MIN,
    private val agreeMargin: Double = AGREE_MARGIN,
) {
    data class Result(val lines: List<ScanLine>, val leftoverNames: List<NameHit>, val leftoverDetections: List<Detection>)

    private class Piece(
        val nameCode: String,
        val medId: Long?,
        val candidates: List<MatchCandidate>,
        val nameFlag: Flag,
        val pockets: List<Detection>,
        val strip: Detection,
        val text: String?,
    )

    fun resolve(detections: List<Detection>, names: List<NameHit>): Result {
        val strips = detections.filter { it.cls == DetClass.STRIP }.sortedByDescending { it.confidence }
        if (strips.isEmpty()) return Result(emptyList(), names, detections)
        val pockets = detections.filter { it.cls.isPiece }
        val usedPockets = HashSet<Detection>()
        val usedNames = HashSet<NameHit>()
        val pieces = mutableListOf<Piece>()
        // Medicines the model sees as strips somewhere in this photo. Text naming one of them next to a different
        // strip was read off the neighbouring piece (pieces touch or overlap in group photos), not this one.
        val stripMedIds = strips.mapNotNull { s -> s.label?.let(medicineFor) }.toSet()

        for (s in strips) {
            // Tilted strips (oriented models) are tested along their own axes, so a neighbour's pockets stay out.
            val margin = 0.1f * (s.obb?.let { minOf(it.w, it.h) } ?: max(s.box.width, s.box.height))
            val mine = pockets.filter { it !in usedPockets && s.containsPoint(it.cx, it.cy, margin) }
            usedPockets += mine
            val near = names.filter { it !in usedNames && it.candidates.isNotEmpty() && s.containsPoint(it.box.cx, it.box.cy, margin) }
            usedNames += near
            val modelId = s.label?.let(medicineFor)
            val ocrBest = GroupingDedupe.best(near.filter { h -> modelId == null || h.topId == modelId || h.topId !in stripMedIds })
            val text = near.joinToString(" ") { it.text }.ifBlank { null }

            val piece = when {
                // The text on the strip says the same, or lists the model's pick among its close options
                // (same brand, strength not readable): certain.
                modelId != null && near.any { h -> h.topId == modelId || h.candidates.any { it.id == modelId && it.score >= h.topScore - agreeMargin } } ->
                    Piece("MT", modelId, listOf(MatchCandidate(modelId, 1.0)) + others(near, modelId), Flag.GREEN, mine, s, text)
                // The text names another medicine: believe the text, keep the model's guess as an option.
                ocrBest != null -> {
                    val cands = (ocrBest.candidates + listOfNotNull(modelId?.let { MatchCandidate(it, s.confidence * 0.8) }))
                        .distinctBy { it.id }.sortedByDescending { it.score }.take(3)
                    val nf = flags.nameFlag(ocrBest.topScore, cands.getOrNull(1)?.score).worst(Flag.YELLOW)
                    Piece(if (modelId == null) "T" else "TM", ocrBest.topId, cands, nf, mine, s, text)
                }
                // No readable text: the model alone, only when very sure, and still to be checked.
                modelId != null && s.confidence >= modelAloneMin ->
                    Piece("M", modelId, listOf(MatchCandidate(modelId, s.confidence.toDouble())), Flag.YELLOW, mine, s, text)
                // Not sure: unknown medicine, with the model's guess offered.
                else -> Piece("M", null, listOfNotNull(modelId?.let { MatchCandidate(it, s.confidence.toDouble()) }), Flag.RED, mine, s, text)
            }
            pieces += piece
        }

        val lines = pieces.groupBy { it.medId ?: -System.identityHashCode(it).toLong() }.values.map { merge(it) }
        val namedIds = pieces.mapNotNull { it.medId }.toSet()
        // Text hits elsewhere for a medicine already counted from its strip would add it twice.
        val leftoverNames = names.filter { it !in usedNames && it.topId !in namedIds }
        val leftoverDets = detections.filter { it.cls != DetClass.STRIP && it !in usedPockets }
        return Result(lines, leftoverNames, leftoverDets)
    }

    private fun others(near: List<NameHit>, exclude: Long): List<MatchCandidate> =
        near.flatMap { it.candidates }.filter { it.id != exclude }.distinctBy { it.id }.sortedByDescending { it.score }.take(2)

    private fun merge(group: List<Piece>): ScanLine {
        val first = group.first()
        val info = first.medId?.let(infoOf)
        val area = group.map { it.strip.box }.reduce(BBox::union)
        val dets = group.flatMap { it.pockets + it.strip }
        val nameFlag = group.map { it.nameFlag }.reduce(Flag::worst)
        val text = group.mapNotNull { it.text }.distinct().joinToString(" ").ifBlank { null }
        val conf = group.map { it.strip.confidence }.average().toFloat()
        val nameCode = group.map { it.nameCode }.distinct().let { if (it.size == 1) it[0] else it.first { c -> c != "MT" } }
        if (info == null) {
            val n = group.sumOf { it.pockets.size }
            return ScanLine(null, first.candidates, text, n, false, conf, first.candidates.firstOrNull()?.score ?: 0.0,
                SaleUnit.PIECE, n.coerceAtLeast(1), Flag.RED, area, dets, DetectedBy.code(nameCode, if (n > 0) "A" else "N"))
        }
        if (info.kind == MedicineKind.UNIT) {
            return ScanLine(info.id, first.candidates, text, group.size, false, conf, first.candidates.first().score,
                SaleUnit.UNIT, group.size, flags.lineFlag(nameFlag, Flag.GREEN), area, dets, DetectedBy.code(nameCode, "B"))
        }
        val pps = info.piecesPerStrip.coerceAtLeast(1)
        var countFlag = Flag.GREEN
        var pieces = 0
        val countCodes = LinkedHashSet<String>()
        for (p in group) {
            val label = p.strip.label
            countCodes += when {
                p.pockets.isNotEmpty() -> "A"
                label != null && label !in groupA -> "B"
                else -> "A0"
            }
            when {
                p.pockets.isNotEmpty() -> {
                    pieces += p.pockets.size
                    countFlag = countFlag.worst(
                        flags.countFlag(info.kind, false, true, p.pockets.size, p.pockets.map { it.confidence }.average().toFloat()),
                    )
                }
                // Medicines trained without pockets: each strip box is one whole strip.
                label != null && label !in groupA -> pieces += pps
                // Pockets were trained but none found: assume a whole strip and ask to check.
                else -> { pieces += pps; countFlag = countFlag.worst(Flag.YELLOW) }
            }
            if (p.pockets.size > pps) countFlag = countFlag.worst(Flag.YELLOW)
        }
        val q = QuantityResolver.fromDetectedCount(info, pieces)
        return ScanLine(info.id, first.candidates, text, pieces, false, conf, first.candidates.first().score,
            q.unit, q.quantity, flags.lineFlag(nameFlag, countFlag), area, dets, DetectedBy.code(nameCode, countCodes.joinToString("+")))
    }

    companion object {
        /**
         * With no readable text on the strip, the model's name is used from this confidence up (still to be checked).
         * The model names the strips it was trained on reliably even when text on a tilted or upside-down piece
         * cannot be read, so every detected piece goes on the bill.
         */
        const val MODEL_ALONE_MIN = 0.50f
        /** The model's pick counts as agreeing with the text when it scores within this of the text's top match. */
        const val AGREE_MARGIN = 0.12
    }
}

private object GroupingDedupe {
    fun best(hits: List<NameHit>): NameHit? = hits.maxByOrNull { it.topScore }
}
