package org.icculus.chunky.morsecar.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPositionTest {
    private val book = "Chapter one. It was a dark and stormy night."

    private fun positionIn(raw: String, offset: Int = 10) =
        SavedPosition(offset, raw.length, SavedPosition.hashOf(raw))

    @Test
    fun matchesTheTextItWasTakenIn() {
        assertTrue(positionIn(book).matches(book))
    }

    @Test
    fun rejectsADifferentBookOfTheSameLength() {
        // The case a length check can't catch: same size, different text, so the
        // offset would resume somewhere arbitrary.
        val replacement = "Chapter two. It was a bright and clear morning!"
            .padEnd(book.length, ' ').substring(0, book.length)
        assertEquals(book.length, replacement.length)
        assertNotEquals(book, replacement)
        assertFalse(positionIn(book).matches(replacement))
    }

    @Test
    fun rejectsEditedText() {
        assertFalse(positionIn(book).matches(book + " And then it rained."))
        assertFalse(positionIn(book).matches(book.replace("dark", "fine")))
    }

    @Test
    fun trustsPositionsSavedBeforeFingerprintingExisted() {
        // Upgrading users have no stored hash; their positions must still work.
        val legacy = SavedPosition(10, book.length)
        assertEquals(SavedPosition.UNKNOWN_HASH, legacy.textHash)
        assertTrue(legacy.matches(book))
        assertTrue("any text is accepted", legacy.matches("something else entirely"))
    }

    @Test
    fun hashIsNeverTheUnknownSentinel() {
        // A real text whose hash collided with the sentinel would be mistaken for
        // a legacy entry, so the sentinel is reserved.
        assertNotEquals(SavedPosition.UNKNOWN_HASH, SavedPosition.hashOf(""))
        assertNotEquals(SavedPosition.UNKNOWN_HASH, SavedPosition.hashOf(book))
    }

    @Test
    fun fractionStaysInRange() {
        assertEquals(0f, SavedPosition(0, 0).fraction, 0f)
        assertEquals(0f, SavedPosition(50, 0).fraction, 0f)
        assertEquals(1f, SavedPosition(500, 100).fraction, 0f)
        assertEquals(0.5f, SavedPosition(50, 100).fraction, 1e-6f)
    }
}
