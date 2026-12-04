package com.earlln.pianocode.music

import com.earlln.pianocode.music.SheetTextFilter.TextBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards 머무르 "꿈꾸던 어른이 되었나요?" page 1, where G -> F# also moved the tuning legend
 * (`④ = Db` came out as `C`) and the `A` of both TAB clefs.
 */
class NotationLabelTest {

    @Test
    fun `a note named after an equals sign is a label`() {
        val legend = listOf("①", "=", "Eb", "④", "=", "Db")
        assertEquals(setOf(2, 5), SheetTextFilter.labelIndices(legend))
        assertEquals(setOf(1), SheetTextFilter.labelIndices(listOf("②", "=Bb")))
    }

    @Test
    fun `a chord row has no labels`() {
        assertTrue(SheetTextFilter.labelIndices(listOf("G", "B7", "Em", "G/D", "G")).isEmpty())
    }

    /** A letter 20px tall in the column at x = 10, starting at [top]. */
    private fun letter(text: String, top: Int, left: Int = 10) =
        TextBox(text, left, top, left + 14, top + 20)

    @Test
    fun `the letters of a TAB clef are found`() {
        val clef = listOf(letter("T", 0), letter("A", 24), letter("B", 48))
        assertEquals(setOf(1, 2), SheetTextFilter.tabClefIndices(clef))
    }

    @Test
    fun `a clef with one letter unread still gives the other away`() {
        assertEquals(setOf(0, 1), SheetTextFilter.tabClefIndices(listOf(letter("A", 24), letter("B", 48))))
        assertEquals(setOf(1), SheetTextFilter.tabClefIndices(listOf(letter("T", 0), letter("A", 24))))
    }

    @Test
    fun `real chords on separate systems are left alone`() {
        val chords = listOf(letter("A", 0), letter("B", 400), letter("A", 0, left = 300))
        assertTrue(SheetTextFilter.tabClefIndices(chords).isEmpty())
    }

    @Test
    fun `chords side by side on one row are not a stack`() {
        val row = listOf(letter("A", 0, left = 0), letter("B", 0, left = 100))
        assertTrue(SheetTextFilter.tabClefIndices(row).isEmpty())
    }
}
