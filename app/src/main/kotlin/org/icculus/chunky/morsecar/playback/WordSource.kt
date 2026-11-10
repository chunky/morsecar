package org.icculus.chunky.morsecar.playback

import org.icculus.chunky.morsecar.morse.MorseSynthesizer
import org.icculus.chunky.morsecar.morse.MorseTimeline
import org.icculus.chunky.morsecar.morse.MorseTiming
import org.icculus.chunky.morsecar.morse.NormalizedText
import kotlin.math.roundToInt

/**
 * A word with its Morse audio, including the gap that follows it.
 *
 * [sequence] counts words as the source emits them, so the same word coming round
 * again in random mode is still distinguishable — which is what lets skip walk
 * back through what was actually played.
 */
class RenderedWord(
    val text: String,
    val audio: ShortArray,
    val normalizedIndex: Int,
    val sequence: Long,
)

/**
 * Supplies words one at a time, already rendered to PCM. Implementations differ
 * only in which word they pick next; [WordRenderer] does all the rendering.
 *
 * Not thread-safe: only the renderer thread in [WordAudioEngine] calls [nextWord].
 */
interface WordSource {
    /** The next word, or null when there are no more. */
    fun nextWord(): RenderedWord?
}

/**
 * Renders a single word (plus its trailing gap) from a book.
 *
 * The synthesizer's element iterator runs to the end of the book, so the sample
 * count has to come from the timeline: reading any further would append the text
 * that happens to follow the word, cut off partway through an element.
 */
class WordRenderer(
    private val raw: String,
    private val normalized: NormalizedText,
    private val timeline: MorseTimeline,
    private val timing: MorseTiming,
    private val toneHz: Double,
    private val sampleRate: Int,
) {
    constructor(book: LoadedBook, timing: MorseTiming, toneHz: Double, sampleRate: Int) :
        this(book.raw, book.normalized, book.timeline, timing, toneHz, sampleRate)

    val length: Int get() = normalized.length

    fun isGapAt(index: Int): Boolean =
        index < length && NormalizedText.isGap(normalized.text[index])

    /** The first index at or after [from] that isn't a gap, or [length]. */
    fun skipGaps(from: Int): Int {
        var i = from
        while (i < length && NormalizedText.isGap(normalized.text[i])) i++
        return i
    }

    /** The end of the word starting at [wordStart] (exclusive). */
    fun wordEnd(wordStart: Int): Int {
        var i = wordStart
        while (i < length && !NormalizedText.isGap(normalized.text[i])) i++
        return i
    }

    /**
     * The start of the word containing [index], snapping backwards. An index
     * inside a gap moves forward to the next word instead, so the result is
     * always a word start (or [length]).
     *
     * Without this, an index landing mid-word keys only the tail of it.
     */
    fun wordStartAt(index: Int): Int = skipGaps(timeline.wordStart(index.coerceIn(0, length)))

    /**
     * Renders the word at [wordStart] with the gap that follows it. Returns null
     * if [wordStart] isn't the start of a word.
     */
    fun render(wordStart: Int, sequence: Long = 0): RenderedWord? {
        if (wordStart >= length || isGapAt(wordStart)) return null
        val end = wordEnd(wordStart)
        val gapEnd = skipGaps(end)

        val rawStart = normalized.rawOffsetOf(wordStart)
        val rawEnd = normalized.rawOffsetOf(end)
        val text = raw.substring(rawStart, rawEnd.coerceAtMost(raw.length)).trim()
        if (text.isEmpty()) return null

        return RenderedWord(text, renderAudio(wordStart, gapEnd), wordStart, sequence)
    }

    /** The word following the one at [wordStart], for walking the book in order. */
    fun nextWordStart(wordStart: Int): Int = skipGaps(wordEnd(wordStart))

    /** The word before the one at [wordStart]; the first word stays put. */
    fun previousWordStart(wordStart: Int): Int {
        var i = wordStart.coerceIn(0, length) - 1
        while (i >= 0 && NormalizedText.isGap(normalized.text[i])) i--
        return if (i < 0) 0 else wordStartAt(i)
    }

    private fun renderAudio(startIndex: Int, endIndex: Int): ShortArray {
        val durationMs = timeline.timeAtMs(endIndex, timing) - timeline.timeAtMs(startIndex, timing)
        val samples = (durationMs * sampleRate / 1000).roundToInt()
        if (samples <= 0) return ShortArray(0)

        val synth = MorseSynthesizer(timeline, startIndex, sampleRate, timing, toneHz)
        val audio = ShortArray(samples)
        var written = 0
        while (written < samples) {
            val read = synth.read(audio, written, samples - written)
            if (read <= 0) break
            written += read
        }
        return if (written == samples) audio else audio.copyOf(written)
    }
}

/** Walks the book's words in order, then stops. */
class SequentialWordSource(
    private val renderer: WordRenderer,
    startIndex: Int,
) : WordSource {
    private var index = renderer.skipGaps(startIndex)
    private var sequence = 0L

    override fun nextWord(): RenderedWord? {
        while (index < renderer.length) {
            val word = renderer.render(index, sequence)
            index = renderer.nextWordStart(index)
            if (word != null) {
                sequence++
                return word
            }
        }
        return null
    }
}

/**
 * Picks words at random, forever, within a length range.
 *
 * The last [HISTORY_LIMIT] picks are remembered so skip can walk back through
 * them — missing a word and wanting it again is the common case in practice.
 * Walking forward past the newest pick resumes choosing new ones.
 */
class RandomWordSource(
    private val renderer: WordRenderer,
    private val minLength: Int,
    private val maxLength: Int,
) : WordSource {
    /** Word starts of recent picks, oldest first. */
    private val history = ArrayDeque<Int>()
    /** The sequence number of `history[0]`; rises as old picks are evicted. */
    private var baseSequence = 0L
    /** Sequence number of the word [nextWord] will return. */
    private var cursor = 0L

    /** The oldest pick still available to walk back to. */
    val oldestSequence: Long get() = baseSequence

    /** One past the newest pick; asking for this or beyond draws a new word. */
    val nextSequence: Long get() = baseSequence + history.size

    override fun nextWord(): RenderedWord? {
        if (renderer.length == 0) return null
        val slot = (cursor - baseSequence).toInt()
        val start = if (slot in history.indices) {
            history[slot]
        } else {
            val picked = pick() ?: return null
            history.addLast(picked)
            if (history.size > HISTORY_LIMIT) {
                history.removeFirst()
                baseSequence++
            }
            cursor = nextSequence - 1
            picked
        }
        val word = renderer.render(start, cursor) ?: return null
        cursor++
        return word
    }

    /**
     * Makes the next word the one numbered [sequence], clamped to what's still
     * remembered. Past the newest pick this just means "carry on at random".
     */
    fun seekTo(sequence: Long) {
        cursor = sequence.coerceIn(oldestSequence, nextSequence)
    }

    /** A random word start that satisfies the length filter, or null if none turns up. */
    private fun pick(): Int? {
        repeat(MAX_ATTEMPTS) {
            // Snap to the word start: a bare random index is usually mid-word,
            // which would key only its tail.
            val start = renderer.wordStartAt((0 until renderer.length).random())
            if (start < renderer.length && renderer.wordEnd(start) - start in minLength..maxLength) {
                return start
            }
        }
        return null
    }

    private companion object {
        /** Enough tries to find a word in range; a filter matching nothing gives up. */
        const val MAX_ATTEMPTS = 200
        /** How far back skip can walk. */
        const val HISTORY_LIMIT = 16
    }
}
