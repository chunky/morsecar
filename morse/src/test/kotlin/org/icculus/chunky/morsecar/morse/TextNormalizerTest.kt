package org.icculus.chunky.morsecar.morse

import org.junit.Assert.assertEquals
import org.junit.Test

class TextNormalizerTest {
    private val normalizer = TextNormalizer()

    private fun norm(raw: String) = normalizer.normalize(raw).text

    @Test
    fun uppercases() {
        assertEquals("HELLO WORLD", norm("Hello world"))
    }

    @Test
    fun mapsTypographicPunctuation() {
        // Punctuation is keyed as a word of its own; the apostrophe in a
        // contraction stays part of the word.
        assertEquals("\" IT'S \" HE SAID ...", norm("“It’s” — he said…"))
    }

    @Test
    fun dashesUsedAsPunctuationAreWordGaps() {
        assertEquals("PLACES STEM FOR STERN", norm("places—stem for stern"))
        assertEquals("ONE TWO THREE", norm("one -- two--three"))
        assertEquals("1914 1918", norm("1914–1918"))
        // A single hyphen between two words joins them, like an apostrophe does;
        // only the separating dashes above break a word.
        assertEquals("SEA-CAPTAIN", norm("sea-captain"))
        assertEquals("WINNIE-THE-POOH", norm("Winnie-the-Pooh"))
        // Not between two word characters, so it is punctuation of its own.
        assertEquals("WAIT - AND SEE", norm("wait - and see"))
        assertEquals("- START", norm("-start"))
    }

    @Test
    fun dropsMarkup() {
        assertEquals("IN DAN . HVALT IS ARCHED", norm("in Dan. _hvalt_ is arched"))
        assertEquals("WEBSTER'S DICTIONARY .", norm("—_Webster’s Dictionary._"))
        assertEquals(false, normalizer.sends('_'))
        assertEquals(true, normalizer.sends('é'))
    }

    @Test
    fun skipsGivenOffsets() {
        val raw = "a =b= c"
        assertEquals("A = B = C", normalizer.normalize(raw).text)
        assertEquals("A B C", normalizer.normalize(raw) { it == 2 || it == 4 }.text)
    }

    @Test
    fun spellsOutLigatures() {
        assertEquals("AENEAS MANOEUVRE THORN", norm("Æneas manœuvre þorn"))
    }

    @Test
    fun dropsInvisibleAndUnsendableCharacters() {
        assertEquals("A B", norm("a\u200f \u200eb £ • # %"))
    }

    @Test
    fun stripsAccentsAndExpandsLigatures() {
        assertEquals("CAFE NAIVE FINE STRASSE", norm("café naïve ﬁne straße"))
    }

    @Test
    fun silentlyDropsUnencodableCharacters() {
        assertEquals("AB C", norm("a*b # c"))
        assertEquals("HI", norm("hi 😀"))
    }

    @Test
    fun collapsesWhitespaceAndTrimsEnds() {
        assertEquals("A B", norm("  a \t  b  "))
    }

    @Test
    fun singleNewlineIsAWordGap() {
        assertEquals("ONE TWO", norm("one\ntwo"))
        assertEquals("ONE TWO", norm("one\r\ntwo"))
    }

    @Test
    fun blankLineIsAParagraphGap() {
        assertEquals("ONE\nTWO", norm("one\n\ntwo"))
        assertEquals("ONE\nTWO", norm("one\r\n  \r\ntwo"))
        assertEquals("ONE\nTWO", norm("one\r\rtwo"))
        assertEquals("ONE\nTWO", norm("one two"))
    }

    @Test
    fun gapsMergeAcrossDroppedCharacters() {
        // A Gutenberg-style section divider between paragraphs.
        assertEquals("END\nSTART", norm("end\n\n*   *   *\n\nstart"))
        assertEquals("A B", norm("a * b"))
    }

    @Test
    fun emptyAndUnsendableInputGiveEmptyText() {
        assertEquals("", norm(""))
        assertEquals("", norm("  \n\n * "))
    }

    @Test
    fun mapsBackToRawOffsets() {
        val raw = "  Hi,\n\nyou…"
        val n = normalizer.normalize(raw)
        // The gaps before ',' and '...' are the punctuation splits; each takes the
        // raw offset of the character after it.
        assertEquals("HI ,\nYOU ...", n.text)
        assertEquals(2, n.rawOffsetOf(0))    // H
        assertEquals(4, n.rawOffsetOf(2))    // split before ',', which is at 4
        assertEquals(4, n.rawOffsetOf(3))    // ','
        assertEquals(5, n.rawOffsetOf(4))    // paragraph gap starts at the first '\n'
        assertEquals(7, n.rawOffsetOf(5))    // Y
        assertEquals(10, n.rawOffsetOf(9))   // all three dots come from '…'
        assertEquals(10, n.rawOffsetOf(11))
        assertEquals(raw.length, n.rawOffsetOf(n.length))
    }

    @Test
    fun findsIndexForRawOffset() {
        val n = normalizer.normalize("ab  cd")
        assertEquals(0, n.indexForRawOffset(0))
        assertEquals(2, n.indexForRawOffset(2))  // the gap
        assertEquals(3, n.indexForRawOffset(3))  // inside the collapsed gap -> next char
        assertEquals(3, n.indexForRawOffset(4))
        assertEquals(n.length, n.indexForRawOffset(6))
    }

    @Test
    fun usesTheGivenAlphabet() {
        val tiny = TextNormalizer(MorseAlphabet.fromJson("""{"symbols": {"E": ".", "T": "-"}}"""))
        assertEquals("TE TET", tiny.normalize("the test").text)
    }
}
