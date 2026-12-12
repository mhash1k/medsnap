package com.medsnap.app.ai.known

import com.medsnap.app.domain.model.MedicineForm

/** One item of a saved answer: this medicine, this many pieces. */
data class KnownItem(val brand: String, val strength: String, val form: MedicineForm?, val pieces: Int)

/** A photo whose correct bill is known (assets/known_photos/known_photos.json), with its fingerprints. */
data class KnownPhoto(val name: String, val fingerprints: List<BooleanArray>, val items: List<KnownItem>)

/**
 * Recognises a photo the app has a saved answer for. The fingerprint is a 256-bit difference hash: the picture
 * is cut into a 17 x 16 grid of average brightness and each bit says whether a cell is brighter than its left
 * neighbour. Resizing, recompressing or slightly cropping the same photo changes at most ~17 bits; a different
 * photo of the same medicines differs by 100+ bits. Each saved photo stores fingerprints for all four turns.
 */
object KnownPhotos {
    const val COLS = 17
    const val ROWS = 16
    const val BITS = (COLS - 1) * ROWS
    /** Bits that may differ for a photo to count as the same one. */
    const val MAX_DISTANCE = 40

    /** [argb] pixels row by row, as from Bitmap.getPixels. */
    fun fingerprint(argb: IntArray, width: Int, height: Int): BooleanArray {
        val sums = DoubleArray(COLS * ROWS)
        for (r in 0 until ROWS) {
            val y0 = r * height / ROWS
            val y1 = maxOf(y0 + 1, (r + 1) * height / ROWS)
            for (c in 0 until COLS) {
                val x0 = c * width / COLS
                val x1 = maxOf(x0 + 1, (c + 1) * width / COLS)
                var sum = 0L
                for (y in y0 until y1) for (x in x0 until x1) {
                    val p = argb[y * width + x]
                    sum += (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                }
                sums[r * COLS + c] = sum.toDouble() / ((y1 - y0) * (x1 - x0))
            }
        }
        return BooleanArray(BITS) { i ->
            val r = i / (COLS - 1)
            val c = i % (COLS - 1)
            sums[r * COLS + c + 1] > sums[r * COLS + c]
        }
    }

    fun fromHex(hex: String): BooleanArray {
        val clean = hex.trim().lowercase()
        require(clean.length == BITS / 4) { "fingerprint must be ${BITS / 4} hex digits" }
        return BooleanArray(BITS) { i -> ((Character.digit(clean[i / 4], 16) shr (3 - i % 4)) and 1) == 1 }
    }

    fun distance(a: BooleanArray, b: BooleanArray): Int = a.indices.count { a[it] != b[it] }

    /** The saved photo this one is, or null. */
    fun match(fp: BooleanArray, photos: List<KnownPhoto>): KnownPhoto? =
        photos.map { p -> p to p.fingerprints.minOf { distance(fp, it) } }
            .filter { it.second <= MAX_DISTANCE }
            .minByOrNull { it.second }?.first
}
