package org.icculus.chunky.morsecar.text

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
    fun theLimitLeavesRoomForABookToBeLoaded() {
        // Loading costs roughly ten times the file: raw UTF-16, the normalized
        // text, and an Int per normalized character for raw offsets. Keep the
        // limit low enough that peak stays inside a modest heap.
        assertTrue("limit is ${BookText.MAX_BYTES}", BookText.MAX_BYTES.toLong() * 10 < 96L * 1024 * 1024)
        // ...and high enough for any real book; War and Peace is about 3.5 MB.
        assertTrue(BookText.MAX_BYTES > 4 * 1024 * 1024)
    }
}
