package com.smartys.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CategoryPrefs.moveBlockIn — reine Block-Verschiebe-Logik.
 * Bug-Report P2-9: "Kategorie-Block nach oben verschieben" hatte einen
 * Off-by-one — der Nachbar landete hinter dem gesamten Rest
 * ([A,B,C,D], Block {B,C} hoch => [B,C,D,A] statt [B,C,A,D]).
 */
class CategoryPrefsTest {

    private val base = listOf("A", "B", "C", "D")

    @Test
    fun `block hoch - neighbor lands directly behind the block`() {
        assertEquals(
            listOf("B", "C", "A", "D"),
            CategoryPrefs.moveBlockIn(base, listOf("B", "C"), up = true)
        )
    }

    @Test
    fun `block runter - neighbor lands directly before the block`() {
        assertEquals(
            listOf("A", "D", "B", "C"),
            CategoryPrefs.moveBlockIn(base, listOf("B", "C"), up = false)
        )
    }

    @Test
    fun `block at top edge cannot move up`() {
        assertNull(CategoryPrefs.moveBlockIn(base, listOf("A", "B"), up = true))
    }

    @Test
    fun `block at bottom edge cannot move down`() {
        assertNull(CategoryPrefs.moveBlockIn(base, listOf("C", "D"), up = false))
    }

    @Test
    fun `single element is not a block (classic moveUp/Down path)`() {
        assertNull(CategoryPrefs.moveBlockIn(base, listOf("C"), up = true))
    }

    @Test
    fun `block of three keeps internal order when moved up`() {
        // Block {B,C,D} hoch: tauscht mit A => [B,C,D,A]
        assertEquals(
            listOf("B", "C", "D", "A"),
            CategoryPrefs.moveBlockIn(base, listOf("B", "C", "D"), up = true)
        )
    }

    @Test
    fun `larger list block up`() {
        // Block {B,C} tauscht mit dem Nachbar direkt darueber (Y)
        val list = listOf("X", "Y", "B", "C", "Z")
        assertEquals(
            listOf("X", "B", "C", "Y", "Z"),
            CategoryPrefs.moveBlockIn(list, listOf("B", "C"), up = true)
        )
    }

    @Test
    fun `larger list block down`() {
        val list = listOf("X", "B", "C", "Y", "Z")
        assertEquals(
            listOf("X", "Y", "B", "C", "Z"),
            CategoryPrefs.moveBlockIn(list, listOf("B", "C"), up = false)
        )
    }
}
