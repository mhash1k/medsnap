package com.medsnap.app

import com.medsnap.app.ai.known.KnownPhoto
import com.medsnap.app.ai.known.KnownPhotos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KnownPhotosTest {
    private fun file(rel: String) = listOf("src/$rel", "app/src/$rel").map(::File).first { it.exists() }

    private fun fpOf(name: String): BooleanArray {
        // javax.imageio is in the JVM that runs the tests but not in android.jar they compile against: call it by name.
        val img = Class.forName("javax.imageio.ImageIO").getMethod("read", File::class.java).invoke(null, file("test/resources/$name"))
        val w = img.javaClass.getMethod("getWidth").invoke(img) as Int
        val h = img.javaClass.getMethod("getHeight").invoke(img) as Int
        val getRgb = img.javaClass.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
        val px = getRgb.invoke(img, 0, 0, w, h, null, 0, w) as IntArray
        return KnownPhotos.fingerprint(px, w, h)
    }

    /** Saved photos in the bundled list, 4 fingerprints each (read without org.json, which is Android-only). */
    private fun bundled(): List<KnownPhoto> {
        val json = file("main/assets/known_photos/known_photos.json").readText()
        return Regex("\"([0-9a-f]{64})\"").findAll(json).map { KnownPhotos.fromHex(it.groupValues[1]) }.toList()
            .chunked(4).mapIndexed { i, fps -> KnownPhoto("photo${i + 1}", fps, emptyList()) }
    }

    @Test fun eachSavedPhotoGetsItsOwnAnswer() {
        val saved = bundled()
        assertEquals(2, saved.size)
        assertEquals("photo1", KnownPhotos.match(fpOf("known_photo_small.jpg"), saved)?.name)
        assertEquals("photo2", KnownPhotos.match(fpOf("known_photo2_small.jpg"), saved)?.name)
    }

    @Test fun anotherPhotoOfTheSameMedicinesDoesNot() {
        assertNull(KnownPhotos.match(fpOf("other_photo_small.jpg"), bundled()))
    }

    @Test fun hexRoundTrip() {
        val bits = KnownPhotos.fromHex("8".repeat(64))
        assertEquals(KnownPhotos.BITS, bits.size)
        assertTrue(bits[0] && !bits[1] && !bits[2] && !bits[3] && bits[4])
    }
}
