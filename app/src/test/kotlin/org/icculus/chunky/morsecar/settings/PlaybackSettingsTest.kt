package org.icculus.chunky.morsecar.settings

import org.icculus.chunky.morsecar.morse.MorsePresets
import org.icculus.chunky.morsecar.morse.MorseTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSettingsTest {
    @Test
    fun recognizesPresets() {
        for (preset in MorsePresets.all) {
            assertEquals(preset, PlaybackSettings(preset.timing, 600.0).preset)
        }
        assertNull(PlaybackSettings(MorseTiming(21.0, 13.0, 9.0), 600.0).preset)
    }

    @Test
    fun describesPresetOrSpeeds() {
        assertEquals("Standard 20 · 600 Hz", PlaybackSettings(MorseTiming.standard(20.0), 600.0).describe())
        assertEquals("21/13.5/9 WPM · 650 Hz", PlaybackSettings(MorseTiming(21.0, 13.5, 9.0), 650.4).describe())
    }

    @Test
    fun cyclesThroughPresetsKeepingTone() {
        var settings = PlaybackSettings(MorseTiming(21.0, 13.0, 9.0), 700.0)
        val seen = List(MorsePresets.all.size) {
            settings = settings.withNextPreset()
            assertEquals(700.0, settings.toneHz, 0.0)
            settings.preset
        }
        assertEquals(MorsePresets.all, seen)
        assertEquals(MorsePresets.all.first(), settings.withNextPreset().preset)
    }

    @Test
    fun clampsToSliderRanges() {
        val clamped = PlaybackSettings(MorseTiming(100.0, 0.5, 20.0), 5000.0).clamped()
        assertEquals(40.0, clamped.timing.characterWpm, 0.0)
        assertEquals(2.0, clamped.timing.letterSpacingWpm, 0.0)
        assertEquals(1000.0, clamped.toneHz, 0.0)
    }

    @Test
    fun presetsFitTheSliderRanges() {
        for (preset in MorsePresets.all) {
            assertEquals(preset.name, preset.timing, PlaybackSettings(preset.timing, 600.0).clamped().timing)
        }
    }

    // A field left out of clamped() silently reverts, which is how the random
    // toggle once refused to switch on at all.
    @Test
    fun clampedKeepsEveryNonTimingField() {
        val settings = PlaybackSettings(
            MorseTiming.standard(20.0), 600.0,
            randomWords = true, minWordLength = 4, maxWordLength = 9,
        )
        val clamped = settings.clamped()
        assertEquals(settings, clamped)
        assertTrue("randomWords survives", clamped.randomWords)
        assertEquals(4, clamped.minWordLength)
        assertEquals(9, clamped.maxWordLength)
    }

    @Test
    fun defaultWordLengthsSurviveClamping() {
        val d = PlaybackSettings.DEFAULT
        assertEquals(d.minWordLength, d.clamped().minWordLength)
        assertEquals(d.maxWordLength, d.clamped().maxWordLength)
        assertEquals("the default imposes no upper limit", Int.MAX_VALUE, d.effectiveMaxWordLength)
        assertFalse("the default filters nothing", d.filtersWordLength)
    }

    @Test
    fun clampedNeverReturnsAnInvertedWordLengthRange() {
        val base = PlaybackSettings(MorseTiming.standard(20.0), 600.0, randomWords = true)
        for (min in 1..20) {
            for (max in 1..20) {
                val c = base.copy(minWordLength = min, maxWordLength = max).clamped()
                assertTrue("min=$min max=$max", c.minWordLength <= c.maxWordLength)
                assertTrue("min=$min in range", c.minWordLength in PlaybackSettings.WORD_LENGTH_RANGE)
                assertTrue("max=$max in range", c.maxWordLength in PlaybackSettings.WORD_LENGTH_RANGE)
            }
        }
    }

    // A field added to the class but not to affectsAudio() becomes a slider that
    // does nothing, because the audio queue is never rebuilt.
    @Test
    fun affectsAudioNoticesEveryField() {
        val base = PlaybackSettings(
            MorseTiming.standard(20.0), 600.0,
            randomWords = false, minWordLength = 2, maxWordLength = 8,
        )
        val variants = listOf(
            "timing" to base.copy(timing = MorseTiming.standard(25.0)),
            "toneHz" to base.copy(toneHz = 700.0),
            "randomWords" to base.copy(randomWords = true),
            "minWordLength" to base.copy(minWordLength = 3),
            "maxWordLength" to base.copy(maxWordLength = 9),
        )
        for ((name, changed) in variants) {
            assertTrue("$name should rebuild the audio", changed.affectsAudio(base))
        }
        assertFalse("an identical copy should not", base.copy().affectsAudio(base))
    }

    // A NaN tone used to survive clamping, reach storage, and then make every
    // later describe() throw -- a crash that persisted across restarts.
    @Test
    fun clampedRejectsNonFiniteTone() {
        val base = PlaybackSettings(MorseTiming.standard(20.0), 600.0)
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val clamped = base.copy(toneHz = bad).clamped()
            assertTrue("$bad -> ${clamped.toneHz}", clamped.toneHz.isFinite())
            assertTrue(clamped.toneHz in PlaybackSettings.TONE_HZ_RANGE)
            clamped.describe()  // must not throw
        }
    }

    @Test
    fun describeMentionsRandomModeSoTheCarCanShowIt() {
        val base = PlaybackSettings(MorseTiming.standard(20.0), 600.0)
        assertFalse("sequential says nothing", base.describe().contains("Random"))
        assertTrue(base.copy(randomWords = true).describe().contains("Random"))
        val filtered = base.copy(randomWords = true, minWordLength = 3, maxWordLength = 5).describe()
        assertTrue("shows the filter: $filtered", filtered.contains("3-5"))
    }
}
