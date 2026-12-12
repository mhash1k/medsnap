package com.medsnap.app.domain.model

enum class MedicineKind { STRIP, UNIT }

enum class MedicineForm {
    TABLET, CAPSULE, SYRUP, INJECTION, CREAM, DROPS, OTHER;

    val defaultKind: MedicineKind
        get() = if (this == TABLET || this == CAPSULE) MedicineKind.STRIP else MedicineKind.UNIT

    companion object {
        fun parse(value: String): MedicineForm =
            entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) } ?: OTHER
    }
}

enum class SaleUnit { PIECE, STRIP, BOX, UNIT }

/** Ordered from best to worst so that [worst] can compare ordinals. */
enum class Flag {
    GREEN, YELLOW, RED;

    fun worst(other: Flag): Flag = if (other.ordinal > ordinal) other else this
}

enum class LineSource { PHOTO, VOICE, MANUAL }

/**
 * How a photo line was found, stored as "<name>|<count>" (e.g. "MT|A").
 * Name: MT = strip model and the text on the strip agree, M = strip model alone, TM = text, the model said another
 * medicine, T = text matched to the medicine list. Count: A = group A, tablet pockets counted; A0 = group A but no
 * pockets seen, one strip assumed; B = group B, whole strip; C = tablets counted by the count model; N = not counted.
 */
object DetectedBy {
    /** Name and count from a saved answer for a known photo. */
    const val KNOWN = "K"
    fun code(name: String, count: String) = "$name|$count"
    fun name(code: String?): String? = code?.substringBefore('|')?.ifBlank { null }
    fun count(code: String?): String? = code?.substringAfter('|', "")?.ifBlank { null }
}
enum class BillStatus { DRAFT, CONFIRMED, VOID }
enum class DiscountType { PERCENT, FLAT }
enum class MovementReason { SALE, STOCK_IN, ADJUST, RETURN }
enum class AliasSource { OCR, VOICE, MANUAL }
enum class UserRole { OWNER, STAFF }

enum class DetClass {
    /** STRIP: a whole strip or cut piece of a known medicine, named by the strip model ([Detection.label]). */
    TABLET, CAPSULE, BOX, STRIP;

    val isPiece: Boolean get() = this == TABLET || this == CAPSULE

    companion object {
        fun fromIndex(index: Int): DetClass? = entries.getOrNull(index)?.takeIf { it != STRIP }

        /** "tablet", "pocket" -> TABLET; "capsule"; "box"; any other name is a medicine strip. */
        fun fromName(name: String): DetClass = when (name.lowercase()) {
            "tablet", "pocket", "pill" -> TABLET
            "capsule" -> CAPSULE
            "box" -> BOX
            else -> STRIP
        }
    }
}
