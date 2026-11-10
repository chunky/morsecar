package org.icculus.chunky.morsecar.morse

import java.text.Normalizer

/**
 * Text reduced to what can be sent: Morse symbols, [WORD_GAP], and [PARAGRAPH_GAP].
 * There's never a gap at the start or end, and never two gaps in a row.
 *
 * Each character remembers where it came from in the raw text, so saved
 * positions (raw offsets) survive changes to the normalization rules.
 */
class NormalizedText internal constructor(
    val text: String,
    private val rawOffsets: IntArray,
    private val rawLength: Int,
) {
    val length: Int get() = text.length

    /** Offset in the raw text of [index]; [length] maps to the end of the raw text. */
    fun rawOffsetOf(index: Int): Int {
        require(index in 0..length) { "index $index out of 0..$length" }
        return if (index == length) rawLength else rawOffsets[index]
    }

    /** The first character at or after [rawOffset] in the raw text. */
    fun indexForRawOffset(rawOffset: Int): Int {
        var lo = 0
        var hi = length
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (rawOffsets[mid] < rawOffset) lo = mid + 1 else hi = mid
        }
        return lo
    }

    companion object {
        const val WORD_GAP = ' '
        const val PARAGRAPH_GAP = '\n'

        fun isGap(c: Char) = c == WORD_GAP || c == PARAGRAPH_GAP
    }
}

class TextNormalizer(private val alphabet: MorseAlphabet = MorseAlphabet.default) {
    /**
     * Uppercases, maps typographic and accented characters to sendable ones,
     * silently drops markup and anything else unsendable, and collapses
     * whitespace. A run of whitespace containing a blank line is a paragraph
     * break; any other run (including dashes used as punctuation) is a word gap,
     * so hard-wrapped lines read as continuous text. Raw offsets for which
     * [skip] is true (e.g. formatting markers) are dropped like unsendable ones.
     */
    fun normalize(raw: String, skip: (Int) -> Boolean = { false }): NormalizedText {
        val out = StringBuilder(raw.length)
        var offsets = IntArray(raw.length + 16)
        var pendingGap: Char? = null
        var pendingGapOffset = 0

        fun append(c: Char, rawOffset: Int) {
            if (out.length == offsets.size) offsets = offsets.copyOf(offsets.size * 2)
            offsets[out.length] = rawOffset
            out.append(c)
        }

        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (skip(i)) {
                i++
                continue
            }
            if (isBreakAt(raw, i)) {
                val start = i
                var lineBreaks = 0
                while (i < raw.length && isBreakAt(raw, i)) {
                    lineBreaks += when (raw[i]) {
                        '\n', '\u0085', '\u2028' -> 1
                        '\r' -> if (raw.getOrNull(i + 1) == '\n') 0 else 1
                        '\u2029', '\u000C' -> 2
                        else -> 0
                    }
                    i++
                }
                val gap = if (lineBreaks >= 2) NormalizedText.PARAGRAPH_GAP else NormalizedText.WORD_GAP
                if (pendingGap == null) {
                    pendingGap = gap
                    pendingGapOffset = start
                } else if (gap == NormalizedText.PARAGRAPH_GAP) {
                    // Whitespace split by dropped characters: the bigger break wins.
                    pendingGap = gap
                }
                continue
            }
            for (sendable in sendableFor(c)) {
                val gap = pendingGap
                if (gap != null && out.isNotEmpty()) append(gap, pendingGapOffset)
                pendingGap = null
                append(sendable, i)
            }
            i++
        }
        return splitPunctuation(out.toString(), offsets, raw.length)
    }

    /**
     * Puts a word gap between punctuation and the letters beside it, so "WORLD!"
     * is heard as two words. Punctuation is much easier to pick out that way
     * than when it runs straight into a word.
     *
     * A run of punctuation stays together, so `."` is one two-character word
     * rather than two. An apostrophe or hyphen between letters or digits joins
     * instead of separating, so "DON'T" and "SEA-CAPTAIN" are untouched.
     *
     * Runs as a second pass because deciding about an apostrophe needs to look at
     * the character after it, which isn't known while the first pass is building
     * the text.
     */
    private fun splitPunctuation(text: String, offsets: IntArray, rawLength: Int): NormalizedText {
        val out = StringBuilder(text.length)
        var newOffsets = IntArray(text.length + 16)

        fun append(c: Char, rawOffset: Int) {
            if (out.length == newOffsets.size) newOffsets = newOffsets.copyOf(newOffsets.size * 2)
            newOffsets[out.length] = rawOffset
            out.append(c)
        }

        // The last character appended that wasn't a gap; -1 after a gap or at the
        // start, where no boundary is needed (and a gap there would be invalid).
        var previous = -1
        for (i in text.indices) {
            val c = text[i]
            if (NormalizedText.isGap(c)) {
                append(c, offsets[i])
                previous = -1
                continue
            }
            if (previous >= 0 && isWordish(text, i) != isWordish(text, previous)) {
                // The gap takes the following character's raw offset, so offsets
                // stay non-decreasing.
                append(NormalizedText.WORD_GAP, offsets[i])
            }
            append(c, offsets[i])
            previous = i
        }
        return NormalizedText(out.toString(), newOffsets.copyOf(out.length), rawLength)
    }

    /**
     * Whether [text]`[i]` belongs to a word rather than being punctuation.
     *
     * An apostrophe or hyphen directly between two word characters is part of the
     * word, so contractions and compounds stay whole: "DON'T", "SEA-CAPTAIN".
     * Dashes that genuinely separate words — an em dash, or the typed "--" — never
     * reach here, because [isBreakAt] has already turned them into word gaps.
     */
    private fun isWordish(text: String, i: Int): Boolean {
        val c = text[i]
        if (c.isLetterOrDigit()) return true
        if (c !in WORD_INTERNAL) return false
        return text.getOrNull(i - 1)?.isLetterOrDigit() == true &&
            text.getOrNull(i + 1)?.isLetterOrDigit() == true
    }

    /** Whether [c] is keyed (as one or more symbols). Markup and unsendable characters aren't. */
    fun sends(c: Char): Boolean = sendableFor(c).isNotEmpty()

    private fun sendableFor(c: Char): String {
        if (c in MARKUP) return ""
        val upper = c.uppercaseChar()
        if (alphabet.isEncodable(upper)) return upper.toString()
        replacements[c]?.let { return it }
        // Accents, ligatures, ellipses, full-width forms, 'ß' -> "SS", and so on.
        return Normalizer.normalize(c.toString(), Normalizer.Form.NFKD)
            .uppercase()
            .filter(alphabet::isEncodable)
    }

    companion object {
        /**
         * Formatting, not text: Project Gutenberg marks _italics_ with underscores.
         * ('_' has a Morse code, so it would otherwise be keyed.)
         */
        private val MARKUP = setOf('_')

        /** Dashes used as punctuation ("word—word"), read as a pause rather than a hyphen. */
        private val DASH_BREAKS = setOf('–', '—', '―')

        /**
         * Punctuation that joins rather than separates, when it sits directly
         * between two word characters.
         */
        private val WORD_INTERNAL = setOf('\'', '-')

        /** Typographic characters that Unicode decomposition doesn't map to ASCII. */
        private val replacements: Map<Char, String> = buildMap {
            "‘’‚‛′`´".forEach { put(it, "'") }
            "“”„‟″«»".forEach { put(it, "\"") }
            "‐‑‒−".forEach { put(it, "-") }
            // Letters NFKD leaves alone.
            mapOf(
                'æ' to "AE", 'Æ' to "AE", 'œ' to "OE", 'Œ' to "OE", 'ø' to "O", 'Ø' to "O",
                'þ' to "TH", 'Þ' to "TH", 'ð' to "D", 'Ð' to "D", 'đ' to "D", 'Đ' to "D",
                'ł' to "L", 'Ł' to "L", 'ħ' to "H", 'Ħ' to "H",
            ).forEach { (c, s) -> put(c, s) }
        }

        /** A dash used as punctuation, which separates words like a space does. */
        fun isWordBreak(c: Char): Boolean = c in DASH_BREAKS

        /**
         * Whitespace, a punctuation dash, or part of "--" (an old-style typed dash).
         *
         * This is the one authoritative word-break rule: display and skipping use
         * it too, so what's shown on screen can't disagree with what's keyed.
         * Needs the whole string, since "--" is only a break in context.
         */
        fun isBreakAt(raw: String, i: Int): Boolean {
            val c = raw[i]
            if (c.isWhitespace() || isWordBreak(c)) return true
            return c == '-' && (raw.getOrNull(i + 1) == '-' || raw.getOrNull(i - 1) == '-')
        }
    }
}
