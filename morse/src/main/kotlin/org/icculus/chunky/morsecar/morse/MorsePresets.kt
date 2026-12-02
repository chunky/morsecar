package org.icculus.chunky.morsecar.morse

data class MorsePreset(val name: String, val timing: MorseTiming)

/** Preset buttons for the speed sliders. They don't change the tone frequency. */
object MorsePresets {
    val all: List<MorsePreset> = listOf(
        // Standard timing - equal speeds, ordered slowest to fastest
        MorsePreset("Std 15", MorseTiming.standard(15.0)),
        MorsePreset("Std 20", MorseTiming.standard(20.0)),
        MorsePreset("Std 25", MorseTiming.standard(25.0)),
        MorsePreset("Std 30", MorseTiming.standard(30.0)),
        MorsePreset("Std 35", MorseTiming.standard(35.0)),

        // Learning progression - classic Farnsworth
        MorsePreset("Farn 20/10", MorseTiming.farnsworth(20.0, 10.0)),
        MorsePreset("Farn 20/15", MorseTiming.farnsworth(20.0, 15.0)),
        MorsePreset("Farn 18/12", MorseTiming.farnsworth(18.0, 12.0)),

        // Plateau busters - specialized timings for common blocks
        // Comprehension: fast letters, slow word gaps (time to process meaning)
        MorsePreset("Comprehend 20", MorseTiming(20.0, 20.0, 15.0)),
        MorsePreset("Comprehend 25", MorseTiming(25.0, 25.0, 18.0)),

        // Word transition: graduated slowdown (letters→words)
        MorsePreset("Words 20", MorseTiming(20.0, 18.0, 15.0)),
        MorsePreset("Words 25", MorseTiming(25.0, 22.0, 18.0)),
    )
}
