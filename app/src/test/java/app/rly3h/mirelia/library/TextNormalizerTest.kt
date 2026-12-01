package app.rly3h.mirelia.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormalizerTest {
    @Test
    fun foldsWidthKanaAndCase() {
        assertEquals("はろー abc", TextNormalizer.normalizeSearch("ﾊﾛｰ ＡＢＣ"))
        assertEquals("はろー abc", TextNormalizer.normalizeSearch("  ハロー Abc "))
        assertEquals("", TextNormalizer.normalizeSearch(null))
    }

    @Test
    fun sortKeyDropsOneLeadingArticle() {
        assertEquals("beatles", TextNormalizer.sortKey("The Beatles"))
        assertEquals("band", TextNormalizer.sortKey("A Band"))
        // Only a whole word followed by more text counts as an article.
        assertEquals("the", TextNormalizer.sortKey("The"))
        assertEquals("theory", TextNormalizer.sortKey("Theory"))
        assertEquals("the end", TextNormalizer.sortKey("The The End"))
    }

    @Test
    fun everyTermMustMatchSomeField() {
        val fields = listOf("はろー world", "abc", "").map(TextNormalizer::normalizeSearch)
        assertTrue(TextNormalizer.matches(TextNormalizer.searchTerms("ハロ ＡＢ"), fields))
        assertTrue(TextNormalizer.matches(TextNormalizer.searchTerms("   "), fields))
        assertFalse(TextNormalizer.matches(TextNormalizer.searchTerms("world xyz"), fields))
    }

    @Test
    fun sortedByKeyPutsMissingLastAndKeepsTies() {
        val items = listOf("b" to 2, "x" to null, "a" to 1, "c" to 2, "y" to null)
        assertEquals(listOf("a", "b", "c", "x", "y"), items.sortedByKey(descending = false) { it.second }.map { it.first })
        assertEquals(listOf("b", "c", "a", "x", "y"), items.sortedByKey(descending = true) { it.second }.map { it.first })
    }
}
