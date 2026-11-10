package org.icculus.chunky.morsecar.playback

import org.icculus.chunky.morsecar.morse.MorseTimeline
import org.icculus.chunky.morsecar.morse.MorseTiming
import org.icculus.chunky.morsecar.morse.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class WordSourceTest {
    private val sampleRate = 8000

    /** A book's text plus the renderer under test, so spans can be checked independently. */
    private class Book(raw: String, timing: MorseTiming, sampleRate: Int) {
        val normalized = TextNormalizer().normalize(raw)
        val timeline = MorseTimeline(normalized)
        val timing = timing
        val sampleRate = sampleRate
        val renderer = WordRenderer(raw, normalized, timeline, timing, 600.0, sampleRate)

        /** Samples the span [from, to) should occupy, derived from the timeline. */
        fun frames(from: Int, to: Int): Int {
            val ms = timeline.timeAtMs(to, timing) - timeline.timeAtMs(from, timing)
            return (ms * sampleRate / 1000).roundToInt()
        }
    }

    private fun book(raw: String, timing: MorseTiming = MorseTiming.standard(20.0)) =
        Book(raw, timing, sampleRate)

    private fun words(source: WordSource, limit: Int = 100): List<RenderedWord> {
        val out = ArrayList<RenderedWord>()
        while (out.size < limit) out.add(source.nextWord() ?: break)
        return out
    }

    // --- Rendering spans -----------------------------------------------------
    // The synthesizer's elements run to the end of the book, so a word's sample
    // count has to come from the timeline. Getting this wrong appends the
    // following text, chopped mid-element, which is audible as mangled Morse.

    @Test
    fun wordAudioCoversExactlyTheWordAndItsGap() {
        val b = book("THE QUICK BROWN FOX")
        val word = b.renderer.render(0)!!
        val gapEnd = b.renderer.skipGaps(b.renderer.wordEnd(0))
        assertEquals("THE", word.text)
        assertEquals(b.frames(0, gapEnd), word.audio.size)
    }

    @Test
    fun everyWordEndsInSilenceAndNeverKeysTheNextWord() {
        val b = book("THE QUICK BROWN FOX")
        var index = 0
        var seen = 0
        while (index < b.renderer.length) {
            val word = b.renderer.render(index) ?: break
            val end = b.renderer.wordEnd(index)
            val gapFrames = b.frames(end, b.renderer.skipGaps(end))
            if (gapFrames > 0) {
                val tail = word.audio.copyOfRange(word.audio.size - gapFrames, word.audio.size)
                assertTrue("${word.text} ends in its gap", tail.all { it == 0.toShort() })
            }
            assertTrue("${word.text} is keyed", word.audio.any { it != 0.toShort() })
            index = b.renderer.nextWordStart(index)
            seen++
        }
        assertEquals(4, seen)
    }

    @Test
    fun paragraphGapIsLongerThanAWordGap() {
        // The same word either side, so the trailing gap is the only difference:
        // 7 units for a word gap against 10 for a paragraph.
        val wordGap = book("ALPHA BETA").renderer.render(0)!!
        val paragraphGap = book("ALPHA\n\nBETA").renderer.render(0)!!
        assertEquals("ALPHA", wordGap.text)
        assertEquals("ALPHA", paragraphGap.text)
        assertTrue("paragraph gap is longer", paragraphGap.audio.size > wordGap.audio.size)
    }

    @Test
    fun slowerWordSpacingMakesLongerAudio() {
        val fast = book("ALPHA BETA", MorseTiming.standard(20.0)).renderer.render(0)!!
        val slow = book("ALPHA BETA", MorseTiming(20.0, 20.0, 5.0)).renderer.render(0)!!
        assertTrue("the word-gap slider lengthens the chunk", slow.audio.size > fast.audio.size)
    }

    // --- Word boundaries ----------------------------------------------------

    @Test
    fun wordStartAtSnapsBackwardsFromInsideAWord() {
        val b = book("ALPHA BETA")
        // Every index inside ALPHA resolves to its start, not to a suffix.
        for (i in 0 until b.renderer.wordEnd(0)) {
            assertEquals("index $i", 0, b.renderer.wordStartAt(i))
        }
    }

    @Test
    fun wordStartAtMovesForwardOutOfAGap() {
        val b = book("ALPHA BETA")
        val gap = b.renderer.wordEnd(0)
        assertTrue(b.renderer.isGapAt(gap))
        assertEquals(b.renderer.nextWordStart(0), b.renderer.wordStartAt(gap))
    }

    // --- Sequential ----------------------------------------------------------

    @Test
    fun sequentialYieldsEveryWordInOrderThenStops() {
        val b = book("ALPHA BETA GAMMA")
        val source = SequentialWordSource(b.renderer, 0)
        assertEquals(listOf("ALPHA", "BETA", "GAMMA"), words(source).map { it.text })
        assertNull("stops at the end of the book", source.nextWord())
    }

    @Test
    fun sequentialStartingMidWordBeginsAtThatWord() {
        val b = book("ALPHA BETA GAMMA")
        val betaStart = b.renderer.nextWordStart(0)
        assertEquals(
            listOf("BETA", "GAMMA"),
            words(SequentialWordSource(b.renderer, betaStart)).map { it.text },
        )
    }

    @Test
    fun sequentialStartingOnAGapSkipsToTheNextWord() {
        val b = book("ALPHA BETA")
        val gap = b.renderer.wordEnd(0)
        assertEquals(listOf("BETA"), words(SequentialWordSource(b.renderer, gap)).map { it.text })
    }

    @Test
    fun singleWordBookYieldsOneWordWithAudio() {
        val b = book("SOLO")
        val source = SequentialWordSource(b.renderer, 0)
        val only = source.nextWord()
        assertEquals("SOLO", only?.text)
        assertTrue("the last word still has audio", (only?.audio?.size ?: 0) > 0)
        assertNull(source.nextWord())
    }

    // --- Random --------------------------------------------------------------

    @Test
    fun randomOnlyEverPicksWholeWords() {
        val b = book("HELLO WORLD GOODBYE")
        val vocabulary = setOf("HELLO", "WORLD", "GOODBYE")
        // A bare random index is usually mid-word; without snapping back, this
        // yields fragments like "ORLD" and the Morse sounds truncated.
        for (word in words(RandomWordSource(b.renderer, 1, 20), limit = 80)) {
            assertTrue("'${word.text}' is a whole word", word.text in vocabulary)
            assertEquals(word.normalizedIndex, b.renderer.wordStartAt(word.normalizedIndex))
            assertNotNull(b.renderer.render(word.normalizedIndex))
        }
    }

    @Test
    fun randomRespectsTheLengthFilter() {
        val b = book("A TO THE FOUR LETTER ELEPHANTS")
        val picked = words(RandomWordSource(b.renderer, minLength = 3, maxLength = 4), limit = 80)
        assertTrue("found words", picked.isNotEmpty())
        for (word in picked) {
            assertTrue("'${word.text}' is 3..4 letters", word.text.length in 3..4)
        }
    }

    @Test
    fun randomFilterCanSelectTheLongestWordOnly() {
        val b = book("A TO THE ELEPHANTS")
        val picked = words(RandomWordSource(b.renderer, minLength = 9, maxLength = 9), limit = 20)
        assertTrue("found the one match", picked.isNotEmpty())
        assertTrue(picked.all { it.text == "ELEPHANTS" })
    }

    @Test
    fun randomKeepsGoingPastTheEndOfTheBook() {
        val b = book("ALPHA BETA GAMMA")
        // Far more words than the book holds: random practice must never run out.
        assertEquals(50, words(RandomWordSource(b.renderer, 1, 20), limit = 50).size)
    }

    // --- Punctuation as words ------------------------------------------------

    @Test
    fun punctuationIsOfferedAsItsOwnWord() {
        val b = book("hello world! wait, what?")
        // Text keeps the book's own spelling and case, since it's shown on screen.
        val words = words(SequentialWordSource(b.renderer, 0)).map { it.text }
        assertEquals(listOf("hello", "world", "!", "wait", ",", "what", "?"), words)
    }

    @Test
    fun aPunctuationRunCountsItsCharactersForTheLengthFilter() {
        val b = book("stop.\" go on")
        // `."` is a single two-character word, so a 2..2 filter reaches it -- along
        // with the other two-character words.
        val picked = words(RandomWordSource(b.renderer, minLength = 2, maxLength = 2), limit = 60)
        assertTrue("found words", picked.isNotEmpty())
        assertTrue("all two characters", picked.all { it.text.length == 2 })
        assertTrue("the punctuation run is selectable", picked.any { it.text == ".\"" })
    }

    @Test
    fun aLongWordFilterExcludesPunctuation() {
        val b = book("the magnificent elephants, indeed!")
        val picked = words(RandomWordSource(b.renderer, minLength = 5, maxLength = 20), limit = 40)
        assertTrue("found words", picked.isNotEmpty())
        for (word in picked) {
            assertTrue("'${word.text}' is a real word", word.text.any { it.isLetterOrDigit() })
        }
    }

    @Test
    fun punctuationWordsStillCarryAudioAndATrailingGap() {
        val b = book("yes! no")
        val bang = words(SequentialWordSource(b.renderer, 0)).first { it.text == "!" }
        assertTrue("keyed", bang.audio.any { it != 0.toShort() })
        assertTrue("has a trailing gap", bang.audio.takeLast(8).all { it == 0.toShort() })
    }

    @Test
    fun randomGivesUpWhenNoWordMatchesTheFilter() {
        val b = book("A TO THE")
        // Nothing is 10+ letters, so this reports exhaustion rather than looping.
        assertNull(RandomWordSource(b.renderer, minLength = 10, maxLength = 20).nextWord())
    }

    // --- Random history (what skip walks through) ----------------------------

    @Test
    fun randomNumbersWordsConsecutively() {
        val b = book("ALPHA BETA GAMMA")
        val picked = words(RandomWordSource(b.renderer, 1, 20), limit = 8)
        assertEquals((0L until 8L).toList(), picked.map { it.sequence })
    }

    @Test
    fun seekingBackReplaysTheSameWords() {
        val b = book("ALPHA BETA GAMMA DELTA EPSILON")
        val source = RandomWordSource(b.renderer, 1, 20)
        val first = words(source, limit = 6)

        // Walk back three, as a skip-back would, and expect those exact words.
        source.seekTo(first.last().sequence - 2)
        val replayed = words(source, limit = 3)
        assertEquals(first.takeLast(3).map { it.text }, replayed.map { it.text })
        assertEquals(first.takeLast(3).map { it.sequence }, replayed.map { it.sequence })
    }

    @Test
    fun walkingForwardPastTheNewestPickDrawsNewWords() {
        val b = book("ALPHA BETA GAMMA")
        val source = RandomWordSource(b.renderer, 1, 20)
        val first = words(source, limit = 4)
        source.seekTo(first.last().sequence - 1)
        // Re-play the tail, then carry on past it into fresh picks.
        val onward = words(source, limit = 4)
        assertEquals(first.takeLast(2).map { it.sequence }, onward.take(2).map { it.sequence })
        assertEquals(listOf(4L, 5L), onward.drop(2).map { it.sequence })
    }

    @Test
    fun seekingBeyondWhatIsRememberedClampsInsteadOfBreaking() {
        val b = book("ALPHA BETA GAMMA")
        val source = RandomWordSource(b.renderer, 1, 20)
        words(source, limit = 3)

        source.seekTo(-100)
        assertEquals("clamps to the oldest pick", 0L, source.nextWord()!!.sequence)

        source.seekTo(9999)
        // Clamped to "draw a new word", which continues the numbering.
        assertEquals(3L, source.nextWord()!!.sequence)
    }

    @Test
    fun historyDoesNotGrowWithoutBound() {
        val b = book("ALPHA BETA GAMMA")
        val source = RandomWordSource(b.renderer, 1, 20)
        words(source, limit = 60)
        // Old picks fall off, so walking back stops at what's still remembered
        // rather than reaching sequence 0.
        assertTrue("oldest pick has moved on", source.oldestSequence > 0)
        assertEquals(60L, source.nextSequence)
        source.seekTo(0)
        assertEquals(source.oldestSequence, source.nextWord()!!.sequence)
    }
}
