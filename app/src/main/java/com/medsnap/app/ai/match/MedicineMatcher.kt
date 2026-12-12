package com.medsnap.app.ai.match

import com.medsnap.app.ai.ocr.TextNormalizer
import com.medsnap.app.domain.model.MedicineForm
import com.medsnap.app.domain.model.MedicineKind

data class MatchEntry(
    val id: Long,
    val brand: String,
    val strength: String,
    val generic: String,
    val company: String,
    val kind: MedicineKind,
    val banglaName: String? = null,
    val aliases: List<String> = emptyList(),
    val form: MedicineForm? = null,
) {
    internal val brandTokenList: List<String> = TextNormalizer.brandTokens(brand)
    internal val brandKey: String = brandTokenList.joinToString(" ")
    /** Products sold under their generic name ("Paracetamol 500 mg"): the generic is printed on every strip, so it is weak evidence. */
    internal val isGenericNamed: Boolean = brandKey.isNotEmpty() && brandKey == TextNormalizer.brandTokens(generic).joinToString(" ")
    internal val brandLower: String = brand.lowercase().replace('-', ' ')
    internal val strengthKey: String? = TextNormalizer.firstStrengthKey(strength)
    /** Every strength of a combination ("250 mg+125 mg" -> 250MG, 125MG). */
    internal val strengthKeys: List<String> = TextNormalizer.strengths(strength).map { it.key }.distinct()
    /** "375" for 250 mg+125 mg: the number printed after the brand on combination packs. */
    internal val comboTotal: String? = if (strengthKeys.size < 2) null else {
        val nums = strengthKeys.map { k -> k.takeWhile { c -> c.isDigit() || c == '.' }.toDoubleOrNull() }
        if (nums.any { it == null }) null
        else nums.sumOf { it ?: 0.0 }.let { t -> if (t % 1.0 == 0.0) t.toLong().toString() else t.toString() }
    }
    internal val strengthNumber: String? = TextNormalizer.strengths(strength).firstOrNull()?.value
    internal val aliasKeys: List<String> = aliases.map { TextNormalizer.brandTokens(it).joinToString(" ") }.filter { it.isNotEmpty() }
    internal val aliasLower: List<String> = aliases.map { it.lowercase().trim() }.filter { it.isNotEmpty() }
    internal val phonetic: String = PhoneticKey.of(brandLower)
    internal val companyWord: String? = TextNormalizer.brandTokens(company).firstOrNull()
    internal val genericWord: String? = TextNormalizer.brandTokens(generic).firstOrNull()
}

data class MatchCandidate(val id: Long, val score: Double)

/**
 * A medicine name read on one photo line. [confirmed] when the strength printed nearby agrees; otherwise it is a
 * near-exact brand without a readable strength, which the scan keeps only if the same brand is read more than once.
 */
data class LineMatch(val candidates: List<MatchCandidate>, val confirmed: Boolean)

/**
 * In-memory fuzzy index over all medicines.
 * OCR score = 0.6 x brand similarity + 0.3 x strength match + 0.1 x company/generic match. Brand similarity is the
 * mean of Jaro-Winkler and edit similarity: Jaro-Winkler alone rates shared prefixes too high ("SECLO" ~ "SECLOGEN"),
 * which matters with ~23k brands.
 * When the text has no strength at all the strength weight is dropped and the rest is rescaled.
 */
class MedicineMatcher(entries: List<MatchEntry>) {

    private val all: List<MatchEntry> = entries
    private val byId: Map<Long, MatchEntry> = entries.associateBy { it.id }
    private val byFirstLetter: Map<Char, List<MatchEntry>> = buildMap<Char, MutableList<MatchEntry>> {
        for (e in entries) {
            val keys = (listOf(e.brandKey) + e.aliasKeys).mapNotNull { it.firstOrNull() }.toSet()
            for (k in keys) getOrPut(k) { mutableListOf() }.add(e)
        }
    }

    /** Every word that appears in some generic name (PARACETAMOL, ESOMEPRAZOLE, ...). */
    private val genericWords: Set<String> = entries.flatMap { TextNormalizer.brandTokens(it.generic) }.toSet()

    /** First word of every company name (BEXIMCO, SQUARE, ...): printed on packs but never a medicine name alone. */
    private val companyWords: Set<String> = entries.mapNotNull { it.companyWord }.toSet()

    val size: Int get() = all.size

    fun entry(id: Long): MatchEntry? = byId[id]

    fun entriesWithBrand(brandLower: String): List<MatchEntry> = all.filter { it.brandLower == brandLower }

    // ---------------------------------------------------------------- OCR

    fun matchOcrBlock(blockText: String, fullText: String = blockText, limit: Int = 3): List<MatchCandidate> {
        val tokens = TextNormalizer.brandTokens(blockText)
        if (tokens.isEmpty()) return emptyList()
        return scoreOcr(
            windows = windows(tokens, 3), ownTokens = tokens, allTokens = tokens,
            textStrengths = TextNormalizer.strengths(blockText).map { it.key }.toSet(),
            fullTokens = TextNormalizer.brandTokens(fullText).toSet(),
            forms = formsMentioned(fullText),
            textNumbers = numbersIn(blockText),
        ).take(limit).map { it.candidate }
    }

    /**
     * Matches one OCR line as a possible medicine name, so a photo with several medicines gives one hit per
     * printed brand instead of one per text block. The brand must start on this line (it may run onto
     * [nextLine], e.g. "Napa®" / "Rapid"); strengths come from the nearby [context] lines.
     * Returns nothing unless the line holds a confident brand match (lines that only carry a generic name,
     * strength or other print are context, not names).
     */
    fun matchOcrLine(line: String, nextLine: String?, context: String, fullText: String, limit: Int = 3): LineMatch? {
        val fullTokens = TextNormalizer.brandTokens(fullText).toSet()
        val genericsInPhoto = fullTokens.filter { it in genericWords }
        val own = TextNormalizer.brandTokens(line).filter { t ->
            // Scraps ("OM", "AH", "ES") match some of the ~23k short brand names by chance.
            t.count(Char::isLetter) >= MIN_NAME_LETTERS &&
                // The tail of a generic printed on the strip ("CETAMOL" from "PARACETAMOL") is not a brand. A generic's
                // start is allowed: many brands are one (Fexo / Fexofenadine).
                genericsInPhoto.none { g -> g.length > t.length && g.indexOf(t) > 0 }
        }
        if (own.isEmpty() || own.all { it in genericWords || it in companyWords }) return null
        val all = own + TextNormalizer.brandTokens(nextLine.orEmpty()).take(2)
        val windows = buildList {
            for (i in own.indices) for (len in 1..3) {
                if (i + len > all.size) break
                add(all.subList(i, i + len).joinToString(" "))
            }
        }
        val textStrengths = TextNormalizer.strengths(context).map { it.key }.toSet()
        val scored = scoreOcr(windows, own, all, textStrengths, fullTokens, forms = formsMentioned("$context $fullText"), textNumbers = numbersIn("$line $context"))
        // A strip prints its strength next to the brand: a name is confirmed when that strength is there. A
        // near-exact brand with no readable strength is returned unconfirmed (the caller wants it seen twice).
        val confirmed = scored.firstOrNull { s ->
            s.brandSim >= LINE_ANCHOR_MIN && (
                s.strengthMatched ||
                    ((textStrengths.isEmpty() || s.entry.strengthKey == null) && s.brandSim >= NO_STRENGTH_MIN_SIM &&
                        s.entry.brandKey.count(Char::isLetter) >= NO_STRENGTH_MIN_LETTERS)
                )
        }
        val best = confirmed ?: scored.firstOrNull {
            it.brandSim >= NO_STRENGTH_MIN_SIM && it.entry.brandKey.count(Char::isLetter) >= MIN_REPEAT_LETTERS
        } ?: return null
        return LineMatch((listOf(best) + scored.filter { it !== best }).take(limit).map { it.candidate }, confirmed != null)
    }

    /**
     * Brand-like words that match nothing in the list, e.g. a medicine missing from the catalog. A strip prints its
     * brand alone on a line, several times; so a one-word line (5+ letters) seen at least twice that is not a generic,
     * a company or a word from a line already matched counts as an unknown medicine name.
     */
    fun unknownNames(lines: List<String>, matchedLines: Collection<String>): List<String> {
        val matchedWords = matchedLines.flatMap { TextNormalizer.brandTokens(it) }.toSet()
        val counts = HashMap<String, Int>()
        val shown = HashMap<String, String>()
        for (line in lines) {
            val toks = TextNormalizer.brandTokens(line)
            val t = toks.singleOrNull() ?: continue
            if (t.length < UNKNOWN_MIN_LETTERS || !t.all(Char::isLetter)) continue
            if (t in genericWords || t in companyWords || t in matchedWords || t in PACK_WORDS) continue
            counts[t] = (counts[t] ?: 0) + 1
            shown.putIfAbsent(t, line.trim().trimEnd('®', '*', '.', ',').trim())
        }
        return counts.filterValues { it >= 2 }.keys.mapNotNull { shown[it] }
    }

    private class Scored(val entry: MatchEntry, val brandSim: Double, val allWordsSeen: Boolean, val strengthMatched: Boolean, var score: Double) {
        val candidate: MatchCandidate get() = MatchCandidate(entry.id, score.coerceIn(0.0, 1.0))
    }

    /**
     * Score = 0.6 x brand similarity + 0.3 x strength match + 0.1 x company/generic match (strength weight dropped
     * when the text has none). Then the more specific brand wins: when "Napa Rapid" is fully seen, "Napa" is
     * ranked below it.
     */
    private fun scoreOcr(
        windows: List<String>,
        ownTokens: List<String>,
        allTokens: List<String>,
        textStrengths: Set<String>,
        fullTokens: Set<String>,
        forms: Set<MedicineForm>,
        textNumbers: Set<String> = emptySet(),
    ): List<Scored> {
        // Same brand and strength often exists as tablet, suppository, syrup... Prefer the form printed on the
        // pack; with no form word, a photo is most likely a tablet or capsule strip.
        val likelyForms = forms.ifEmpty { setOf(MedicineForm.TABLET, MedicineForm.CAPSULE) }
        val pool: Collection<MatchEntry> = if (all.size <= FULL_SCAN_MAX) all else LinkedHashSet<MatchEntry>().apply {
            for (w in windows) {
                // Also index by the 2nd letter: OCR often adds a stray first character ("kNapa").
                listOfNotNull(w.firstOrNull(), w.getOrNull(1)).forEach { c ->
                    byFirstLetter[c]?.let { addAll(it) }
                    ocrSwapLetters(c).forEach { o -> byFirstLetter[o]?.let { addAll(it) } }
                }
            }
        }
        val scored = pool.mapNotNull { e ->
            // Short aliases ("es" for Ace) are for voice; on a photo they match stray letters.
            var brandSim = (listOf(e.brandKey) + e.aliasKeys.filter { it.length >= 4 }).maxOf { key -> windows.maxOf { spokenSimilarity(it, key) } }
            // Multi-word brand: every word must be there, but tolerate OCR noise in each ("kNapa Rapfd").
            var allWordsSeen = false
            if (e.brandTokenList.size > 1) {
                val first = ownTokens.maxOf { spokenSimilarity(it, e.brandTokenList[0]) }
                val rest = e.brandTokenList.drop(1).map { bt -> allTokens.maxOf { spokenSimilarity(it, bt) } }
                if (first >= WORD_MIN && rest.all { it >= WORD_MIN }) {
                    allWordsSeen = true
                    brandSim = maxOf(brandSim, (rest + first).average())
                }
            }
            if (brandSim < 0.70) return@mapNotNull null
            if (e.isGenericNamed) brandSim *= GENERIC_NAMED_FACTOR
            val company = if ((e.companyWord != null && e.companyWord in fullTokens) ||
                (e.genericWord != null && e.genericWord in fullTokens)
            ) 1.0 else 0.0
            // Combinations must match every strength: Tyclav 250 mg+125 mg and 500 mg+125 mg share the 125 mg.
            // Packs often print the total as a bare number: "Tyclav 375" = 250 mg + 125 mg.
            val strengthShare = when {
                e.strengthKeys.isEmpty() -> 0.0
                e.comboTotal != null && e.comboTotal in textNumbers -> 1.0
                else -> e.strengthKeys.count { it in textStrengths }.toDouble() / e.strengthKeys.size
            }
            val strengthMatched = strengthShare == 1.0
            val score = if (textStrengths.isEmpty()) {
                // No "mg" strength read; a combination total ("375") still tips the balance.
                (0.6 * brandSim + 0.1 * company) / 0.7 * 0.95 + 0.05 * strengthShare
            } else {
                0.6 * brandSim + 0.3 * strengthShare + 0.1 * company
            }
            val formPenalty = if (e.form != null && e.form !in likelyForms) FORM_MISMATCH else 0.0
            Scored(e, brandSim, allWordsSeen, strengthMatched, (score - formPenalty).coerceIn(0.0, 1.0))
        }
        // "Napa" is a prefix of "Napa Rapid": if the longer brand is seen as well, the shorter one must not win.
        for (a in scored) {
            for (b in scored) {
                if (b.entry.brandTokenList.size <= a.entry.brandTokenList.size) continue
                if (b.entry.brandTokenList.subList(0, a.entry.brandTokenList.size) != a.entry.brandTokenList) continue
                if (b.allWordsSeen || b.brandSim >= a.brandSim - 0.02) a.score = minOf(a.score, b.score - SPECIFIC_LEAD)
            }
        }
        return scored
            .groupBy { it.entry.id }.map { (_, v) -> v.maxBy { it.score } }
            .sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.entry.brandTokenList.size }.thenBy { it.entry.id })
    }

    private fun numbersIn(text: String): Set<String> = BARE_NUMBER.findAll(text).map { it.value }.toSet()

    private fun formsMentioned(text: String): Set<MedicineForm> =
        TextNormalizer.tokens(text).mapNotNullTo(HashSet()) { FORM_WORDS[it] }

    private fun ocrSwapLetters(c: Char): List<Char> = when (c) {
        'O' -> listOf('0'); 'I' -> listOf('L', '1'); 'L' -> listOf('I'); 'S' -> listOf('5'); else -> emptyList()
    }

    // ---------------------------------------------------------------- Voice

    /**
     * Matches a spoken span (already lowercased Latin, optionally with the original Bangla text).
     * Score is the mean of Jaro-Winkler and normalised edit similarity (JW alone is too lenient on
     * short words), raised to [PHONETIC_SCORE] when phonetic keys agree so it still needs a tap.
     */
    fun matchSpoken(span: String, original: String? = null, kindHint: MedicineKind? = null, limit: Int = 3): List<MatchCandidate> {
        val s = span.lowercase().trim()
        if (s.isEmpty()) return emptyList()
        val key = PhoneticKey.of(s)
        val scored = all.map { e ->
            var sim = spokenSimilarity(s, e.brandLower)
            for (a in e.aliasLower) sim = maxOf(sim, spokenSimilarity(s, a))
            if (key.length >= 2 && key == e.phonetic && sim > 0.6) sim = maxOf(sim, PHONETIC_SCORE)
            if (original != null && e.banglaName != null && original.isNotBlank()) {
                if (original.trim() == e.banglaName.trim()) sim = 1.0
                else sim = maxOf(sim, JaroWinkler.similarity(original.trim(), e.banglaName.trim()) - 0.03)
            }
            e to sim
        }
        val filtered = if (kindHint != null && scored.any { it.first.kind == kindHint && it.second >= 0.6 }) {
            scored.filter { it.first.kind == kindHint }
        } else scored
        return topDistinct(filtered.filter { it.second >= 0.5 }.map { MatchCandidate(it.first.id, it.second) }, limit)
    }

    // ---------------------------------------------------------------- Search

    /** Brand, generic, Bangla name and alias search for the manual add bar. */
    fun search(query: String, limit: Int = 30): List<Long> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val ranked = all.mapNotNull { e ->
            val brand = e.brand.lowercase()
            val generic = e.generic.lowercase()
            val rank = when {
                brand.startsWith(q) -> 0
                brand.contains(q) -> 1
                generic.startsWith(q) -> 2
                generic.contains(q) -> 3
                e.banglaName?.contains(query.trim()) == true -> 2
                e.aliasLower.any { it.startsWith(q) } -> 2
                else -> null
            }
            rank?.let { e to it }
        }.sortedWith(compareBy({ it.second }, { it.first.brand.length }, { it.first.brand }))
        if (ranked.isNotEmpty()) return ranked.take(limit).map { it.first.id }
        return all.map { it to JaroWinkler.similarity(q, it.brandLower) }
            .filter { it.second >= 0.80 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first.id }
    }

    companion object {
        /** Phonetic-only matches stay below the green threshold so staff confirm them. */
        const val PHONETIC_SCORE = 0.84
        /** A line counts as a medicine name only with at least this brand similarity. */
        const val LINE_ANCHOR_MIN = 0.82
        private const val MIN_NAME_LETTERS = 3
        private const val NO_STRENGTH_MIN_SIM = 0.95
        private const val NO_STRENGTH_MIN_LETTERS = 5
        private const val MIN_REPEAT_LETTERS = 4
        private const val UNKNOWN_MIN_LETTERS = 5
        /** Words printed on many strips that are not medicine names. */
        private val PACK_WORDS = setOf(
            "PHARMACEUTICALS", "PHARMACEUTICAL", "LABORATORIES", "LIMITED", "TECHNOLOGY", "EQUIVALENT", "HEALTHCARE",
            "INDUSTRIES", "MANUFACTURED", "PROTECT", "LIGHT", "MOISTURE", "CHILDREN", "STORE", "DOSAGE", "PHYSICIAN",
            "DIRECTED", "TABLET", "TABLETS", "CAPSULE", "CAPSULES", "BLISTER",
        )
        private const val WORD_MIN = 0.80
        private const val GENERIC_NAMED_FACTOR = 0.92
        private const val SPECIFIC_LEAD = 0.06
        private const val FULL_SCAN_MAX = 3000
        private const val FORM_MISMATCH = 0.06
        private val BARE_NUMBER = Regex("""(?<![\d.])\d+(?:\.\d+)?(?![\d.])""")
        private val FORM_WORDS = mapOf(
            "TABLET" to MedicineForm.TABLET, "TABLETS" to MedicineForm.TABLET, "TAB" to MedicineForm.TABLET,
            "CAPSULE" to MedicineForm.CAPSULE, "CAPSULES" to MedicineForm.CAPSULE, "CAP" to MedicineForm.CAPSULE,
            "SYRUP" to MedicineForm.SYRUP, "SUSPENSION" to MedicineForm.SYRUP,
            "INJECTION" to MedicineForm.INJECTION, "INJ" to MedicineForm.INJECTION, "VIAL" to MedicineForm.INJECTION, "AMPOULE" to MedicineForm.INJECTION,
            "CREAM" to MedicineForm.CREAM, "OINTMENT" to MedicineForm.CREAM, "GEL" to MedicineForm.CREAM,
            "DROP" to MedicineForm.DROPS, "DROPS" to MedicineForm.DROPS,
            "SUPPOSITORY" to MedicineForm.OTHER, "SUPPOSITORIES" to MedicineForm.OTHER, "SACHET" to MedicineForm.OTHER, "INHALER" to MedicineForm.OTHER,
        )

        fun spokenSimilarity(a: String, b: String): Double {
            if (a == b) return 1.0
            val maxLen = maxOf(a.length, b.length).coerceAtLeast(1)
            val lev = 1.0 - Levenshtein.distance(a, b).toDouble() / maxLen
            return (JaroWinkler.similarity(a, b) + lev) / 2.0
        }

        fun windows(tokens: List<String>, maxLen: Int): List<String> {
            val out = mutableListOf<String>()
            for (i in tokens.indices) {
                for (len in 1..maxLen) {
                    if (i + len > tokens.size) break
                    out += tokens.subList(i, i + len).joinToString(" ")
                }
            }
            return out
        }

        fun topDistinct(list: List<MatchCandidate>, limit: Int): List<MatchCandidate> =
            list.groupBy { it.id }.map { (_, v) -> v.maxBy { it.score } }
                .sortedWith(compareByDescending<MatchCandidate> { it.score }.thenBy { it.id })
                .take(limit)
    }
}
