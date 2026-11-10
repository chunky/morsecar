package org.icculus.chunky.morsecar.text

import org.icculus.chunky.morsecar.morse.NormalizedText
import org.icculus.chunky.morsecar.morse.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What's shown and skipped has to agree with what's keyed. These two used to
 * disagree about `--`, the usual Project Gutenberg dash: it broke a word in the
 * Morse but not on screen, so skip counts drifted and the title line showed two
 * keyed words glued together.
 */
class BookDisplayTest {
    private fun display(raw: String) = BookDisplay(TextMarkup.parse(raw))

    /** The words as they will actually be keyed. */
    private fun keyedWords(raw: String): List<String> {
        val markup = TextMarkup.parse(raw)
        val text = TextNormalizer().normalize(raw, markup::isMarker).text
        return text.split(NormalizedText.WORD_GAP, NormalizedText.PARAGRAPH_GAP)
            .filter { it.isNotEmpty() }
    }

    /** The words as the screen and the skip buttons see them. */
    private fun displayedWords(raw: String): List<String> {
        val rules = display(raw)
        val words = ArrayList<String>()
        val current = StringBuilder()
        for (i in raw.indices) {
            if (rules.isSeparator(raw, i)) {
                if (current.isNotEmpty()) words.add(current.toString())
                current.clear()
            } else if (rules.isShown(raw, i)) {
                current.append(raw[i])
            }
        }
        if (current.isNotEmpty()) words.add(current.toString())
        return words
    }

    @Test
    fun doubleDashSeparatesWordsForDisplayJustAsItDoesForKeying() {
        val raw = "He paused--then spoke"
        assertEquals(listOf("HE", "PAUSED", "THEN", "SPOKE"), keyedWords(raw))
        assertEquals(4, displayedWords(raw).size)
    }

    @Test
    fun separatorsInTheRawTextSplitWordsForDisplayAndForKeyingAlike() {
        // Keying splits more finely than display, because punctuation is keyed as
        // its own word with no separator character in the raw text to show for it.
        // Ignoring those, the two must agree -- which is what the `--` rule is about.
        val samples = listOf(
            "He paused--then spoke--and left",
            "alpha -- beta",
            "plain words with no dashes",
            "em—dash and en–dash",
            "hyphenated-word stays whole",
            "Chapter one\n\nChapter two",
            "_italics_ and *bold* dropped",
        )
        for (raw in samples) {
            assertEquals("'$raw'", displayedWords(raw).size, keyedRunsBetweenSeparators(raw))
        }
    }

    /** Keyed words, re-joined across splits that no raw separator accounts for. */
    private fun keyedRunsBetweenSeparators(raw: String): Int {
        val markup = TextMarkup.parse(raw)
        val normalized = TextNormalizer().normalize(raw, markup::isMarker)
        val rules = display(raw)
        var runs = if (normalized.length > 0) 1 else 0
        for (i in 0 until normalized.length) {
            if (!NormalizedText.isGap(normalized.text[i])) continue
            // A real separator sits in the raw text at this gap; a punctuation
            // split points at the following character instead.
            val at = normalized.rawOffsetOf(i)
            if (at < raw.length && rules.isSeparator(raw, at)) runs++
        }
        return runs
    }

    @Test
    fun punctuationIsKeyedAsItsOwnWord() {
        assertEquals(listOf("HELLO", "WORLD", "!"), keyedWords("hello world!"))
        assertEquals(listOf("WAIT", "...", "WHAT", "?"), keyedWords("wait... what?"))
        // A run of punctuation stays together, so it is one short word.
        assertEquals(listOf("STOP", ".\"", "NEXT"), keyedWords("stop.\" Next"))
    }

    @Test
    fun apostrophesStayInsideWords() {
        assertEquals(listOf("DON'T"), keyedWords("don't"))
        assertEquals(listOf("IT'S", "FINE"), keyedWords("it's fine"))
        assertEquals(listOf("O'CLOCK"), keyedWords("o'clock"))
    }

    @Test
    fun apostrophesNotInsideAWordAreTheirOwnWord() {
        // Nothing follows the apostrophe in a plural possessive, so it splits off.
        assertEquals(listOf("DOGS", "'"), keyedWords("dogs'"))
        assertEquals(listOf("'", "QUOTED", "'"), keyedWords("'quoted'"))
    }

    @Test
    fun aHyphenBetweenTwoWordsJoinsThem() {
        assertEquals(listOf("A", "WELL-KNOWN", "FACT"), keyedWords("a well-known fact"))
        assertEquals(listOf("WINNIE-THE-POOH"), keyedWords("Winnie-the-Pooh"))
    }

    @Test
    fun dashesThatSeparateWordsStillSeparateThem() {
        // An em dash and the typed "--" are separators, not hyphens, and aren't keyed.
        assertEquals(listOf("YES", "NO"), keyedWords("yes—no"))
        assertEquals(listOf("YES", "NO"), keyedWords("yes--no"))
        // A spaced hyphen isn't joining anything, so it's punctuation of its own.
        assertEquals(listOf("YES", "-", "NO"), keyedWords("yes - no"))
    }
}
