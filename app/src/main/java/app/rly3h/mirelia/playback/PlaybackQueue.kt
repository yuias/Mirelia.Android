package app.rly3h.mirelia.playback

import kotlin.random.Random

/** One queue slot. [uid] is unique for the life of the queue, so duplicates of one file differ. */
data class QueueEntry(val uid: Long, val path: String)

enum class RepeatMode { OFF, ALL, ONE }

/**
 * The play queue: entries, the current entry, repeat mode and an optional shuffle permutation.
 *
 * Pure Kotlin and not thread-safe; callers use it from one thread. Range arguments follow
 * `Player.removeMediaItems` and `Player.moveMediaItems`: `toIndex` is exclusive, and `newIndex`
 * is the index of the first moved entry once the range has been taken out of the list.
 * Out-of-range arguments throw [IllegalArgumentException].
 *
 * The play order is the identity while shuffle is off and the stored permutation while it is
 * on. [nextIndex], [previousIndex], [autoAdvanceIndex], [shuffleOrder] and the choice of a new
 * current entry on removal all read the same sequence, and none of the queries changes state
 * or draws from [random].
 */
class PlaybackQueue(private val random: Random) {
    private val items = mutableListOf<QueueEntry>()

    /** Permutation of entry indices in play order. Maintained only while shuffle is on. */
    private val permutation = mutableListOf<Int>()

    private var lastUid = 0L

    val entries: List<QueueEntry> get() = items.toList()

    /** Index into [entries]; -1 when the queue is empty. */
    var currentIndex: Int = -1
        private set

    var shuffle: Boolean = false
        set(value) {
            if (value == field) return
            field = value
            permutation.clear()
            if (value) rebuildPermutation()
        }

    var repeat: RepeatMode = RepeatMode.OFF

    /** The current entry, or null when the queue is empty. */
    val current: QueueEntry? get() = items.getOrNull(currentIndex)

    /** Replaces the queue with [paths] and makes [startIndex] current. Uids are never reused. */
    fun set(paths: List<String>, startIndex: Int) {
        require(paths.isEmpty() || startIndex in paths.indices) {
            "startIndex $startIndex out of range for ${paths.size} paths"
        }
        items.clear()
        paths.forEach { items.add(QueueEntry(++lastUid, it)) }
        currentIndex = if (items.isEmpty()) -1 else startIndex
        permutation.clear()
        if (shuffle) rebuildPermutation()
    }

    /**
     * Inserts [paths] before [index]. Into an empty queue, the first new entry becomes current.
     * Under shuffle, each new entry lands at a random position after the current one in play
     * order, so it is still going to be played.
     */
    fun add(index: Int, paths: List<String>) {
        require(index in 0..items.size) { "index $index out of range for ${items.size} entries" }
        if (paths.isEmpty()) return
        val wasEmpty = items.isEmpty()
        val count = paths.size
        items.addAll(index, paths.map { QueueEntry(++lastUid, it) })
        if (wasEmpty) {
            currentIndex = 0
        } else if (currentIndex >= index) {
            currentIndex += count
        }
        if (!shuffle) return
        if (wasEmpty) {
            rebuildPermutation()
            return
        }
        for (i in permutation.indices) {
            if (permutation[i] >= index) permutation[i] += count
        }
        val currentPosition = permutation.indexOf(currentIndex)
        for (newEntry in index until index + count) {
            permutation.add(random.nextInt(currentPosition + 1, permutation.size + 1), newEntry)
        }
    }

    /**
     * Removes the entries in `[fromIndex, toIndex)`. When the current entry is among them, the
     * next surviving entry in play order becomes current. With none after it, repeat ALL and
     * ONE wrap to the first surviving entry. Under ONE with entries after it, ExoPlayer ends
     * playback instead (its subsequent-period search returns the removed window itself); that
     * looks accidental, so the next entry takes over here as it does under ALL.
     *
     * With repeat OFF and none after it, the first surviving entry in play order becomes current
     * and the call returns true: playback has run off the end, as in ExoPlayer, which then moves
     * to STATE_ENDED on the first window of the play order. Returns false in every other case.
     */
    fun remove(fromIndex: Int, toIndex: Int): Boolean {
        require(fromIndex in 0..toIndex && toIndex <= items.size) {
            "range [$fromIndex, $toIndex) out of range for ${items.size} entries"
        }
        if (fromIndex == toIndex) return false
        val removed = fromIndex until toIndex
        val removedCount = toIndex - fromIndex
        val order = playOrder()
        val survivors = order.filter { it !in removed }
        var ranOffEnd = false
        val newCurrent = when {
            survivors.isEmpty() -> null
            currentIndex !in removed -> currentIndex
            else -> {
                val position = order.indexOf(currentIndex)
                order.drop(position + 1).firstOrNull { it !in removed } ?: survivors.first().also {
                    ranOffEnd = repeat == RepeatMode.OFF
                }
            }
        }
        items.subList(fromIndex, toIndex).clear()
        fun shifted(index: Int) = if (index >= toIndex) index - removedCount else index
        currentIndex = newCurrent?.let(::shifted) ?: -1
        if (shuffle) {
            val kept = permutation.filter { it !in removed }.map(::shifted)
            permutation.clear()
            permutation.addAll(kept)
        }
        return ranOffEnd
    }

    /**
     * Moves the entries in `[fromIndex, toIndex)` so the first of them ends up at [newIndex].
     * The current entry and the play order, as a sequence of entries, are unchanged.
     */
    fun move(fromIndex: Int, toIndex: Int, newIndex: Int) {
        require(fromIndex in 0..toIndex && toIndex <= items.size) {
            "range [$fromIndex, $toIndex) out of range for ${items.size} entries"
        }
        val count = toIndex - fromIndex
        require(newIndex in 0..items.size - count) {
            "newIndex $newIndex out of range for ${items.size} entries"
        }
        if (fromIndex == toIndex || fromIndex == newIndex) return
        val rest = items.indices.filter { it < fromIndex || it >= toIndex }
        val oldIndexAtNewPosition = rest.take(newIndex) + (fromIndex until toIndex) + rest.drop(newIndex)
        val newIndexOf = IntArray(items.size)
        oldIndexAtNewPosition.forEachIndexed { position, old -> newIndexOf[old] = position }
        val reordered = oldIndexAtNewPosition.map { items[it] }
        items.clear()
        items.addAll(reordered)
        currentIndex = newIndexOf[currentIndex]
        for (i in permutation.indices) permutation[i] = newIndexOf[permutation[i]]
    }

    /** Makes [index] current. The shuffle permutation is kept as it is. */
    fun jumpTo(index: Int) {
        require(index in items.indices) { "index $index out of range for ${items.size} entries" }
        currentIndex = index
    }

    /** Records that playback moved on to [index] by itself. */
    fun advanceTo(index: Int) = jumpTo(index)

    /** Entry index that plays when the current one ends; repeat ONE gives the current index. */
    fun autoAdvanceIndex(): Int? =
        if (repeat == RepeatMode.ONE && currentIndex >= 0) {
            currentIndex
        } else {
            followingIndex(wrap = repeat == RepeatMode.ALL)
        }

    /**
     * Entry index for a user "next". Only repeat ALL wraps: Media3 navigates with repeat ONE
     * treated as OFF (`BasePlayer.getRepeatModeForNavigation`), so a wrap here would be offered
     * as a command that the player then ignores.
     */
    fun nextIndex(): Int? = followingIndex(wrap = repeat == RepeatMode.ALL)

    /** Entry index for a user "previous"; like [nextIndex], only repeat ALL wraps. */
    fun previousIndex(): Int? {
        if (items.isEmpty()) return null
        val order = playOrder()
        val position = order.indexOf(currentIndex)
        return when {
            position > 0 -> order[position - 1]
            repeat == RepeatMode.ALL -> order.last()
            else -> null
        }
    }

    /** Play order as a permutation of `0 until entries.size`; the identity while shuffle is off. */
    fun shuffleOrder(): IntArray = playOrder().toIntArray()

    private fun playOrder(): List<Int> = if (shuffle) permutation else items.indices.toList()

    private fun followingIndex(wrap: Boolean): Int? {
        if (items.isEmpty()) return null
        val order = playOrder()
        val position = order.indexOf(currentIndex)
        return when {
            position < order.lastIndex -> order[position + 1]
            wrap -> order.first()
            else -> null
        }
    }

    /** A new random permutation with the current entry first. */
    private fun rebuildPermutation() {
        permutation.clear()
        if (items.isEmpty()) return
        permutation.add(currentIndex)
        permutation.addAll(items.indices.filter { it != currentIndex }.shuffled(random))
    }
}
