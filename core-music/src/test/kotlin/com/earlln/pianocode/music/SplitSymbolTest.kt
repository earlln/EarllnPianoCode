package com.earlln.pianocode.music

import com.earlln.pianocode.music.SheetTextFilter.TextBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards 머무르 "꿈꾸던 어른이 되었나요?" bar 11, where the sheet prints `D sus4` with a gap.
 *
 * The scanner read `D` and `sus4` as two words. `D` converted to `C#` and `sus4` was never
 * looked at, so G -> F# came out as `C#` drawn over the old `D` with the old `sus4` beside it.
 */
class SplitSymbolTest {

    /** A word on a chord row 20px tall, starting at [left] and [width] wide. */
    private fun box(text: String, left: Int, width: Int) =
        TextBox(text, left, 100, left + width, 120)

    @Test
    fun `a suffix printed after a gap rejoins its root`() {
        val row = listOf(box("C", 0, 14), box("D", 200, 14), box("sus4", 224, 40))
        assertEquals(listOf("C", "Dsus4"), SheetTextFilter.joinSplitSymbols(row).map { it.text })
        val joined = SheetTextFilter.joinSplitSymbols(row)[1]
        assertEquals(200, joined.left)
        assertEquals(264, joined.right)
    }

    @Test
    fun `minor and minor seventh split the same way rejoin too`() {
        val row = listOf(box("E", 0, 14), box("m", 20, 14), box("B", 200, 14), box("m7", 220, 24))
        assertEquals(listOf("Em", "Bm7"), SheetTextFilter.joinSplitSymbols(row).map { it.text })
    }

    @Test
    fun `the next chord is never taken for a suffix`() {
        val row = listOf(box("G", 0, 14), box("D", 20, 14), box("B7", 40, 24))
        assertEquals(listOf("G", "D", "B7"), SheetTextFilter.joinSplitSymbols(row).map { it.text })
    }

    @Test
    fun `a far-off word is not pulled in`() {
        val row = listOf(box("D", 0, 14), box("7", 120, 10))
        assertEquals(listOf("D", "7"), SheetTextFilter.joinSplitSymbols(row).map { it.text })
    }

    @Test
    fun `a word on another line is not pulled in`() {
        val row = listOf(box("D", 0, 14), TextBox("m", 20, 200, 34, 220))
        assertEquals(2, SheetTextFilter.joinSplitSymbols(row).size)
    }

    @Test
    fun `lyrics and accidentals are not suffixes`() {
        assertTrue(SheetTextFilter.isSplitSuffix("sus4"))
        assertTrue(SheetTextFilter.isSplitSuffix("m7"))
        assertTrue(SheetTextFilter.isSplitSuffix("/D"))
        assertFalse(SheetTextFilter.isSplitSuffix("요"))
        assertFalse(SheetTextFilter.isSplitSuffix("D"))
        assertFalse(SheetTextFilter.isSplitSuffix("b5"))
        assertFalse(SheetTextFilter.isSplitSuffix("hello"))
    }

    @Test
    fun `the rejoined symbol transposes whole`() {
        val printed = "Dsus4"
        val original = ChordParser.parse(printed, requireUppercaseRoot = true)!!
        val converted = Transposer.convert(
            original,
            Key(Note(4, 0), ScaleType.MAJOR),
            Key(Note(3, 1), ScaleType.MAJOR),
            ConversionMode.TRANSPOSE,
        ).converted
        assertEquals("C#sus4", ChordStyle.restyle(printed, original, converted))
    }
}
