package org.icculus.chunky.morsecar.text

import org.icculus.chunky.morsecar.playback.PreparedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookTextLimitTest {
    @Test
    fun refusesFilesTooBigToLoadSafely() {
        val tooBig = ByteArray(BookText.MAX_BYTES + 1) { 'a'.code.toByte() }
        val e = runCatching { BookText.decode(tooBig) }.exceptionOrNull()
        assertTrue("expected NotTextException, got $e", e is NotTextException)
    }

    @Test
    fun acceptsAFileAtTheLimit() {
        val atLimit = ByteArray(BookText.MAX_BYTES) { 'a'.code.toByte() }
        assertEquals(BookText.MAX_BYTES, BookText.decode(atLimit).length)
    }

    @Test
    fun aBookAtTheLimitLoadsInAPhoneSizedHeap() {
        // The test JVM's heap is capped to match a phone's (see app/build.gradle.kts),
        // so this runs out of memory if loading a book at the limit wouldn't fit.
        // Worst case: prose dense with punctuation, CRLF line ends, and italics, plus
        // a curly quote, which makes the whole text two bytes a character.
        // Decoded in a function of its own so the bytes can be collected first, as
        // they are in Library.readText.
        val text = PreparedText.of(BookText.decode(worstCaseFileAtTheLimit()))
        assertTrue(text.normalized.length > BookText.MAX_BYTES / 2)
    }

    private fun worstCaseFileAtTheLimit(): ByteArray {
        val paragraph = "\u201CCall me _Ishmael_,\u201D he said; \"some years ago--never mind how long.\"\r\n" +
            "Having little or no money in my purse, and nothing (in particular) to interest me\u2026\r\n\r\n"
        val unit = paragraph.toByteArray(Charsets.UTF_8)
        val bytes = ByteArray(BookText.MAX_BYTES) { ' '.code.toByte() }
        for (at in 0..bytes.size - unit.size step unit.size) unit.copyInto(bytes, at)
        return bytes
    }

    @Test
    fun theLimitCoversARealBook() {
        // War and Peace is about 3.5 MB; the FCC ULS callsign samples are 11 and 23 MB.
        assertTrue(BookText.MAX_BYTES > 24 * 1024 * 1024)
    }
}
