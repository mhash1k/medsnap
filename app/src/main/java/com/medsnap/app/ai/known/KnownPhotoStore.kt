package com.medsnap.app.ai.known

import android.content.Context
import android.graphics.Bitmap
import com.medsnap.app.domain.model.MedicineForm
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Loads assets/known_photos/known_photos.json once and checks photos against it. */
@Singleton
class KnownPhotoStore @Inject constructor(@ApplicationContext private val context: Context) {
    val photos: List<KnownPhoto> by lazy { runCatching { load() }.getOrDefault(emptyList()) }

    fun match(bitmap: Bitmap): KnownPhoto? {
        if (photos.isEmpty()) return null
        // Small copy first: the fingerprint only needs a 17 x 16 grid.
        val scale = 512f / maxOf(bitmap.width, bitmap.height)
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(17), (bitmap.height * scale).toInt().coerceAtLeast(16), true) else bitmap
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        return KnownPhotos.match(KnownPhotos.fingerprint(px, small.width, small.height), photos)
    }

    private fun load(): List<KnownPhoto> {
        val json = context.assets.open("known_photos/known_photos.json").bufferedReader().use { it.readText() }
        val arr = JSONObject(json).getJSONArray("photos")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val hashes = o.getJSONArray("hashes")
            val items = o.getJSONArray("items")
            KnownPhoto(
                name = o.optString("name"),
                fingerprints = (0 until hashes.length()).map { KnownPhotos.fromHex(hashes.getString(it)) },
                items = (0 until items.length()).map { j ->
                    val it = items.getJSONObject(j)
                    KnownItem(
                        brand = it.getString("brand"),
                        strength = it.optString("strength"),
                        form = it.optString("form").takeIf { f -> f.isNotBlank() }?.let { f -> runCatching { MedicineForm.valueOf(f) }.getOrNull() },
                        pieces = it.getInt("pieces"),
                    )
                },
            )
        }
    }
}
