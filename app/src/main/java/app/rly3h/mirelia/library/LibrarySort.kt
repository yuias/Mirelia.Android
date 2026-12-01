package app.rly3h.mirelia.library

enum class SongSortField { TITLE, YEAR }

enum class AlbumSortField { TITLE, ARTIST, YEAR }

enum class ArtistSortField { NAME }

data class SortOrder<F : Enum<F>>(val field: F, val descending: Boolean = false)

/**
 * Sorts by [key], ascending or [descending]. Items without a key go last in either direction,
 * and ties keep their incoming order, so an earlier sort serves as the tie-breaker.
 */
fun <T, K : Comparable<K>> List<T>.sortedByKey(descending: Boolean, key: (T) -> K?): List<T> {
    val (present, missing) = partition { key(it) != null }
    val sorted = if (descending) present.sortedByDescending { key(it)!! } else present.sortedBy { key(it)!! }
    return sorted + missing
}
