package org.icculus.chunky.morsecar.morse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * The per-word rendering the app relies on: a word's sample count has to come
 * from the timeline, because the synthesizer's elements run to the end of the
 * text. Reading past the span appends whatever follows, cut off mid-element.
 */
class WordSpanRenderTest {
    private val sampleRate = 8000
    private val timing = MorseTiming.standard(20.0)
    private val text = TextNormalizer().normalize("THE QUICK BROWN FOX")
    private val timeline = MorseTimeline(text)

    private fun wordEnd(start: Int): Int {
        var i = start
        while (i < text.length && !NormalizedText.isGap(text.text[i])) i++
        return i
    }

    private fun gapEnd(start: Int): Int {
        var i = start
        while (i < text.length && NormalizedText.isGap(text.text[i])) i++
        return i
    }

    private fun spanSamples(start: Int, end: Int) =
        ((timeline.timeAtMs(end, timing) - timeline.timeAtMs(start, timing)) * sampleRate / 1000)
            .roundToInt()

    private fun render(start: Int, samples: Int): ShortArray {
        val synth = MorseSynthesizer(timeline, start, sampleRate, timing, 600.0)
        val out = ShortArray(samples)
        var written = 0
        while (written < samples) {
            val n = synth.read(out, written, samples - written)
            if (n <= 0) break
            written += n
        }
        return out.copyOf(written)
    }

    /** Word starts, as "THE QUICK BROWN FOX" normalizes with single-space gaps. */
    private fun wordStarts(): List<Int> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            starts.add(i)
            i = gapEnd(wordEnd(i))
        }
        return starts
    }

    @Test
    fun spanEndsInTheWordGapAndNeverReachesTheNextWord() {
        for (start in wordStarts().dropLast(1)) {
            val end = wordEnd(start)
            val span = spanSamples(start, gapEnd(end))
            val audio = render(start, span)

            assertEquals("full span rendered from $start", span, audio.size)

            // The gap is 7 units at 20 wpm = 420 ms; the tail must be silent.
            val gapFrames = spanSamples(end, gapEnd(end))
            assertTrue("gap present after word at $start", gapFrames > 0)
            val tail = audio.copyOfRange(audio.size - gapFrames, audio.size)
            assertTrue("word at $start ends in silence", tail.all { it == 0.toShort() })

            // And the word itself actually keyed something.
            assertTrue("word at $start has tone", audio.any { it != 0.toShort() })
        }
    }

    @Test
    fun readingPastTheSpanPullsInTheFollowingText() {
        // This is the defect the span arithmetic prevents: an over-long buffer
        // keeps keying the next word and stops partway through an element.
        val start = wordStarts()[0]
        val span = spanSamples(start, gapEnd(wordEnd(start)))
        val overLong = render(start, span + sampleRate)

        val extra = overLong.copyOfRange(span, overLong.size)
        assertTrue("over-reading leaks the next word", extra.any { it != 0.toShort() })
    }
}
