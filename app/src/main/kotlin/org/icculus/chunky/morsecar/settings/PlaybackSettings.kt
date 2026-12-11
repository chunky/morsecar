package org.icculus.chunky.morsecar.settings

import org.icculus.chunky.morsecar.morse.MorsePreset
import org.icculus.chunky.morsecar.morse.MorsePresets
import org.icculus.chunky.morsecar.morse.MorseTiming
import kotlin.math.abs
import kotlin.math.roundToInt

/** Everything the sliders control. */
data class PlaybackSettings(
    val timing: MorseTiming,
    val toneHz: Double,
    val randomWords: Boolean = false,
    val minWordLength: Int = WORD_LENGTH_RANGE.first,
    val maxWordLength: Int = WORD_LENGTH_RANGE.last,
    /** A bar of the words being sent, floating over other apps while MorseCar is in the background. */
    val floatingWords: Boolean = false,
) {
    /** The preset these speeds match, if any. */
    val preset: MorsePreset? get() = MorsePresets.all.firstOrNull { it.timing.isCloseTo(timing) }

    /**
     * The longest word random mode may pick, with the top of the slider meaning
     * "no limit" rather than exactly [WORD_LENGTH_RANGE]'s end — otherwise the
     * longest words in a book could never be chosen and nothing would say why.
     */
    val effectiveMaxWordLength: Int
        get() = if (maxWordLength >= WORD_LENGTH_RANGE.last) Int.MAX_VALUE else maxWordLength

    /** Whether word-length limits actually exclude anything. */
    val filtersWordLength: Boolean
        get() = minWordLength > WORD_LENGTH_RANGE.first || maxWordLength < WORD_LENGTH_RANGE.last

    /** Whether the already-rendered Morse would sound different, or pick different words. */
    fun affectsAudio(other: PlaybackSettings): Boolean =
        timing != other.timing ||
            toneHz != other.toneHz ||
            randomWords != other.randomWords ||
            minWordLength != other.minWordLength ||
            maxWordLength != other.maxWordLength

    /** Short description for the media notification and Android Auto. */
    fun describe(): String {
        val speeds = preset?.name ?: with(timing) {
            "${characterWpm.format()}/${letterSpacingWpm.format()}/${wordSpacingWpm.format()} WPM"
        }
        // Random mode can only be switched on from the phone, so the car needs
        // to at least say that it's on, and what it's restricted to.
        val mode = if (!randomWords) {
            ""
        } else if (filtersWordLength) {
            " · Random $minWordLength-${if (maxWordLength >= WORD_LENGTH_RANGE.last) "any" else "$maxWordLength"}"
        } else {
            " · Random"
        }
        return "$speeds · ${toneHz.roundToInt()} Hz$mode"
    }

    fun clamped() = PlaybackSettings(
        MorseTiming(
            timing.characterWpm.sane(DEFAULT.timing.characterWpm, CHARACTER_WPM_RANGE),
            timing.letterSpacingWpm.sane(DEFAULT.timing.letterSpacingWpm, SPACING_WPM_RANGE),
            timing.wordSpacingWpm.sane(DEFAULT.timing.wordSpacingWpm, SPACING_WPM_RANGE),
        ),
        toneHz.sane(DEFAULT.toneHz, TONE_HZ_RANGE),
        randomWords,
        minWordLength.coerceIn(WORD_LENGTH_RANGE),
        // An inverted range matches no word at all, which would stall random mode.
        maxWordLength.coerceIn(WORD_LENGTH_RANGE).coerceAtLeast(minWordLength.coerceIn(WORD_LENGTH_RANGE)),
        floatingWords,
    )

    /** The next preset after the current one, keeping the tone; wraps around. */
    fun withNextPreset(): PlaybackSettings {
        val presets = MorsePresets.all
        val next = presets[(presets.indexOf(preset) + 1) % presets.size]
        return copy(timing = next.timing)
    }

    companion object {
        val CHARACTER_WPM_RANGE = 5.0..40.0
        val SPACING_WPM_RANGE = 2.0..40.0
        val TONE_HZ_RANGE = 400.0..1000.0
        val WORD_LENGTH_RANGE = 1..20

        val DEFAULT = PlaybackSettings(MorseTiming.farnsworth(20.0, 10.0), 600.0)

        /**
         * Clamps into [range], falling back to [fallback] for NaN.
         *
         * `NaN.coerceIn(..)` is still NaN, and a NaN that reaches storage makes
         * every later read throw — so it must not get that far.
         */
        private fun Double.sane(fallback: Double, range: ClosedFloatingPointRange<Double>) =
            if (isNaN()) fallback else coerceIn(range)

        private fun MorseTiming.isCloseTo(other: MorseTiming) =
            abs(characterWpm - other.characterWpm) < 0.05 &&
                abs(letterSpacingWpm - other.letterSpacingWpm) < 0.05 &&
                abs(wordSpacingWpm - other.wordSpacingWpm) < 0.05

        private fun Double.format(): String =
            if (abs(this - roundToInt()) < 0.05) roundToInt().toString() else "%.1f".format(this)
    }
}
