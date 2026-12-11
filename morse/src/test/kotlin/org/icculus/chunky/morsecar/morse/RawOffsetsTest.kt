package org.icculus.chunky.morsecar.morse

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class RawOffsetsTest {
    /** Non-decreasing, mostly consecutive, with repeats and jumps like real normalized text. */
    private fun sequence(random: Random, size: Int): IntArray {
        var offset = random.nextInt(5)
        return IntArray(size) {
            if (it > 0) {
                offset += when (random.nextInt(10)) {
                    0 -> 0
                    1 -> 2 + random.nextInt(5)
                    else -> 1
                }
            }
            offset
        }
    }

    private fun build(expected: IntArray) = RawOffsets.Builder().apply { expected.forEach(::add) }.build()

    @Test
    fun matchesAPlainArray() {
        val random = Random(42)
        repeat(200) {
            val expected = sequence(random, random.nextInt(0, 300))
            val offsets = build(expected)
            assertEquals(expected.size, offsets.size)
            val cursor = offsets.cursor()
            for (i in expected.indices) {
                assertEquals("get($i)", expected[i], offsets[i])
                assertEquals("cursor at $i", expected[i], cursor.next())
            }
            val top = (expected.lastOrNull() ?: 0) + 3
            for (raw in -1..top) {
                val naive = expected.indexOfFirst { it >= raw }.let { if (it < 0) expected.size else it }
                assertEquals("firstIndexAtOrAfter($raw)", naive, offsets.firstIndexAtOrAfter(raw))
            }
        }
    }

    @Test
    fun consecutiveOffsetsShareOneRun() {
        // Not observable through the API, but the point of the class: a long
        // run of plain text costs nothing per character.
        val offsets = build(IntArray(1_000_000) { it + 7 })
        assertEquals(500_000, offsets.firstIndexAtOrAfter(500_007))
        assertEquals(999_999 + 7, offsets[999_999])
    }
}
