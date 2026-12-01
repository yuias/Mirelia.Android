package app.rly3h.mirelia.library

import java.text.Normalizer
import java.util.Locale

/**
 * Normalization for search matching and sort keys. The rules follow desktop Mirelia's
 * `TextNormalizer`, so both apps match and order the same library the same way.
 */
object TextNormalizer {
    private val ARTICLES = listOf("the", "a", "an")

    /** NFKC (folds full and half width), katakana to hiragana, lowercase, trimmed. */
    fun normalizeSearch(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val nfkc = Normalizer.normalize(value, Normalizer.Form.NFKC)
        val folded = buildString(nfkc.length) {
            // U+30A1..U+30F6 are the katakana with a hiragana counterpart 0x60 below.
            for (c in nfkc) append(if (c in 'ァ'..'ヶ') c - 0x60 else c)
        }
        return folded.lowercase(Locale.ROOT).trim()
    }

    /** [normalizeSearch] with one leading English article removed, so "The Band" sorts under B. */
    fun sortKey(value: String?): String {
        val normalized = normalizeSearch(value)
        for (article in ARTICLES) {
            if (normalized.length > article.length + 1 &&
                normalized.startsWith(article) &&
                normalized[article.length] == ' '
            ) {
                return normalized.substring(article.length + 1).trimStart()
            }
        }
        return normalized
    }

    /** The normalized whitespace-separated terms of [query]; empty for a blank query. */
    fun searchTerms(query: String): List<String> = normalizeSearch(query).split(WHITESPACE).filter { it.isNotEmpty() }

    /** Whether every term occurs in one of [fields], which must already be [normalizeSearch]ed. */
    fun matches(terms: List<String>, fields: List<String>): Boolean =
        terms.all { term -> fields.any { it.contains(term) } }

    private val WHITESPACE = Regex("\\s+")
}
