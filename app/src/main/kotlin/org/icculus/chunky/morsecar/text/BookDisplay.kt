package org.icculus.chunky.morsecar.text

import org.icculus.chunky.morsecar.morse.TextNormalizer

/**
 * What the phone and car show of a book: only what's keyed, plus spaces and
 * punctuation dashes. Formatting markers (shown as styling instead), stray
 * markup such as footnote `*`s, and unkeyable symbols are hidden, so the screen
 * matches what's heard.
 */
class BookDisplay(private val markup: TextMarkup) : WordRules {
    // Delegates rather than reimplementing: these have to agree with the keyed
    // text, or "--" (the usual Project Gutenberg dash) splits a word in the Morse
    // but not on screen, throwing off skip counts and the title line.
    override fun isSeparator(raw: String, i: Int): Boolean =
        TextNormalizer.isBreakAt(raw, i)

    override fun isShown(raw: String, i: Int): Boolean =
        !markup.isMarker(i) && (isSeparator(raw, i) || normalizer.sends(raw[i]))

    private companion object {
        val normalizer = TextNormalizer()
    }
}
