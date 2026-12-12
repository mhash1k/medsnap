package com.medsnap.app

import com.medsnap.app.ai.known.KnownPhoto
import com.medsnap.app.ai.known.KnownPhotos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

class KnownPhotosTest {
    private fun file(rel: String) = listOf("src/$rel", "app/src/$rel").map(::File).first { it.exists() }

    private fun fpOf(name: String): BooleanArray {
        val img = ImageIO.read(file("test/resources/$name"))
        val px = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        return KnownPhotos.fingerprint(px, img.width, img.height)
    }

    /** First fingerprint stored for the bundled saved photo (read without org.json, which is Android-only). */
    private fun bundled(): List<BooleanArray> {
        val json = file("main/assets/known_photos/known_photos.json").readText()
        return Regex("\"([0-9a-f]{64})\"").findAll(json).map { KnownPhotos.fromHex(it.groupValues[1]) }.toList()
    }

    @Test fun samePhotoMatchesItsSavedAnswer() {
        val saved = KnownPhoto("demo", bundled(), emptyList())
        assertEquals(4, saved.fingerprints.size)
        val fp = fpOf("known_photo_small.jpg")
        assertTrue(saved.fingerprints.minOf { KnownPhotos.distance(fp, it) } <= 15)
        assertNotNull(KnownPhotos.match(fp, listOf(saved)))
    }

    @Test fun anotherPhotoOfTheSameMedicinesDoesNot() {
        val saved = KnownPhoto("demo", bundled(), emptyList())
        assertNull(KnownPhotos.match(fpOf("other_photo_small.jpg"), listOf(saved)))
    }

    @Test fun hexRoundTrip() {
        val bits = KnownPhotos.fromHex("8".repeat(64))
        assertEquals(KnownPhotos.BITS, bits.size)
        assertTrue(bits[0] && !bits[1] && !bits[2] && !bits[3] && bits[4])
    }
}
