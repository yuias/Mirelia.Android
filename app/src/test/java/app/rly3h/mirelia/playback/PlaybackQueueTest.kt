package app.rly3h.mirelia.playback

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueTest {
    private fun queue(seed: Int = 1) = PlaybackQueue(Random(seed))

    private fun paths(count: Int) = List(count) { "/music/$it.flac" }

    private fun PlaybackQueue.uids() = entries.map { it.uid }

    /** Entry uids in play order. */
    private fun PlaybackQueue.playUids() = shuffleOrder().map { entries[it].uid }

    /** Checks the invariants every state must satisfy: a full permutation and a valid current. */
    private fun PlaybackQueue.assertConsistent() {
        assertEquals(entries.indices.toList(), shuffleOrder().sorted())
        assertEquals(entries.isEmpty(), currentIndex == -1)
        if (entries.isNotEmpty()) assertTrue(currentIndex in entries.indices)
    }

    @Test
    fun uidsUniqueAndNonZero() {
        val q = queue()
        q.set(listOf("/a", "/a", "/b"), 0)
        q.add(1, listOf("/a", "/c"))
        q.add(q.entries.size, listOf("/a"))
        val first = q.uids()
        assertTrue(first.all { it > 0 })
        assertEquals(first.size, first.toSet().size)
        assertEquals(6, first.size)

        // A new set and later adds never reuse an earlier uid, even after removals.
        q.remove(0, q.entries.size)
        q.set(listOf("/a", "/a"), 1)
        q.add(0, listOf("/a"))
        val second = q.uids()
        assertTrue(second.all { it > 0 })
        assertEquals(second.size, second.toSet().size)
        assertTrue(second.none { it in first })
    }

    @Test
    fun repeatOneAutoAdvanceRepeatsButUserNavigationDoesNotWrap() {
        val q = queue()
        q.set(paths(3), 1)
        q.repeat = RepeatMode.ONE
        assertEquals(1, q.autoAdvanceIndex())
        assertEquals(2, q.nextIndex())
        assertEquals(0, q.previousIndex())

        // Media3 navigates with repeat ONE treated as OFF, so the ends do not wrap.
        q.advanceTo(2)
        assertEquals(2, q.autoAdvanceIndex())
        assertNull(q.nextIndex())
        q.jumpTo(0)
        assertEquals(0, q.autoAdvanceIndex())
        assertNull(q.previousIndex())
    }

    @Test
    fun repeatAllWraps() {
        val q = queue()
        q.set(paths(3), 2)
        assertNull(q.autoAdvanceIndex())
        assertNull(q.nextIndex())
        q.repeat = RepeatMode.ALL
        assertEquals(0, q.autoAdvanceIndex())
        assertEquals(0, q.nextIndex())

        q.jumpTo(0)
        assertEquals(2, q.previousIndex())
        q.repeat = RepeatMode.OFF
        assertNull(q.previousIndex())

        q.set(paths(1), 0)
        assertNull(q.autoAdvanceIndex())
        q.repeat = RepeatMode.ALL
        assertEquals(0, q.autoAdvanceIndex())
    }

    @Test
    fun shuffleStartsWithCurrentAndVisitsAllOnce() {
        val q = queue()
        q.set(paths(8), 5)
        q.shuffle = true
        val order = q.shuffleOrder()
        assertEquals(5, order[0])
        assertEquals((0 until 8).toList(), order.sorted())

        val visited = mutableListOf(q.currentIndex)
        while (true) {
            val next = q.autoAdvanceIndex() ?: break
            q.advanceTo(next)
            visited.add(next)
        }
        assertEquals(order.toList(), visited)

        // Repeat ALL wraps to the start of the same permutation without reshuffling.
        q.repeat = RepeatMode.ALL
        assertEquals(order[0], q.autoAdvanceIndex())
        assertEquals(order.toList(), q.shuffleOrder().toList())
    }

    @Test
    fun shuffleOffKeepsCurrent() {
        val q = queue()
        q.set(paths(6), 0)
        q.shuffle = true
        q.advanceTo(q.autoAdvanceIndex()!!)
        q.advanceTo(q.autoAdvanceIndex()!!)
        val currentUid = q.current!!.uid
        val permutation = q.shuffleOrder().toList()

        // Setting the same value again must not reshuffle.
        q.shuffle = true
        assertEquals(permutation, q.shuffleOrder().toList())

        q.shuffle = false
        assertEquals(currentUid, q.current!!.uid)
        assertEquals((0 until 6).toList(), q.shuffleOrder().toList())
        assertEquals(q.currentIndex + 1, q.nextIndex() ?: q.entries.size)
        q.assertConsistent()

        // Shuffle enabled before set also starts with the current entry.
        q.shuffle = true
        q.set(paths(5), 3)
        assertEquals(3, q.shuffleOrder()[0])
        q.assertConsistent()
    }

    @Test
    fun removeCurrentPicksNextInPlayOrder() {
        val q = queue()
        q.set(paths(8), 0)
        q.shuffle = true
        // Make the permutation differ from index order after the current entry.
        val order = q.shuffleOrder()
        assertNotEquals(order[1], order[0] + 1)
        val currentIndex = q.currentIndex
        val expectedUid = q.entries[order[1]].uid
        val survivorsInOrder = q.playUids().filter { it != q.current!!.uid }

        q.remove(currentIndex, currentIndex + 1)
        assertEquals(expectedUid, q.current!!.uid)
        assertEquals(survivorsInOrder, q.playUids())
        q.assertConsistent()

        // Shuffle off: the entry after the removed range takes over.
        val plain = queue()
        plain.set(paths(5), 1)
        val after = plain.entries[3].uid
        plain.remove(1, 3)
        assertEquals(after, plain.current!!.uid)
        assertEquals(1, plain.currentIndex)
        plain.assertConsistent()

        // Nothing after the removed tail: ALL and ONE wrap to the first survivor. OFF lands on it
        // too, but reports that playback ran off the end, which is what ExoPlayer does.
        val tailOff = queue()
        tailOff.set(paths(4), 3)
        assertTrue(tailOff.remove(2, 4))
        assertEquals(0, tailOff.currentIndex)
        tailOff.assertConsistent()
        for (mode in listOf(RepeatMode.ALL, RepeatMode.ONE)) {
            val tailWrap = queue()
            tailWrap.set(paths(4), 3)
            tailWrap.repeat = mode
            assertFalse(tailWrap.remove(2, 4))
            assertEquals(0, tailWrap.currentIndex)
        }

        // Shuffled, the first survivor in play order is the one that takes over.
        val tailShuffled = queue()
        tailShuffled.set(paths(6), 2)
        tailShuffled.shuffle = true
        val lastEntry = tailShuffled.shuffleOrder().last()
        tailShuffled.jumpTo(lastEntry)
        val shuffledSurvivors = tailShuffled.playUids().dropLast(1)
        assertTrue(tailShuffled.remove(lastEntry, lastEntry + 1))
        assertEquals(shuffledSurvivors.first(), tailShuffled.current!!.uid)
        assertEquals(shuffledSurvivors, tailShuffled.playUids())
        tailShuffled.assertConsistent()

        // Removing something other than the current entry never reports the end.
        val other = queue()
        other.set(paths(3), 0)
        assertFalse(other.remove(1, 3))

        // Removing everything empties the queue.
        plain.remove(0, plain.entries.size)
        assertEquals(-1, plain.currentIndex)
        assertEquals(0, plain.shuffleOrder().size)
        assertNull(plain.autoAdvanceIndex())
        plain.assertConsistent()
    }

    @Test
    fun removeOtherEntryKeepsCurrentEntry() {
        for (shuffle in listOf(false, true)) {
            val q = queue()
            q.set(paths(7), 4)
            q.shuffle = shuffle
            val currentUid = q.current!!.uid
            val before = q.playUids()
            val removedUids = q.entries.subList(1, 3).map { it.uid }.toSet()
            q.remove(1, 3)
            assertEquals(currentUid, q.current!!.uid)
            assertEquals(before.filter { it !in removedUids }, q.playUids())
            q.assertConsistent()
        }
    }

    @Test
    fun moveKeepsCurrentEntry() {
        for (shuffle in listOf(false, true)) {
            // Current entry inside the moved range, moving up and down.
            val q = queue()
            q.set(paths(8), 3)
            q.shuffle = shuffle
            val currentUid = q.current!!.uid
            val all = q.uids()

            q.move(2, 5, 5)
            assertEquals(listOf(all[0], all[1], all[5], all[6], all[7], all[2], all[3], all[4]), q.uids())
            assertEquals(currentUid, q.current!!.uid)
            q.assertConsistent()

            q.move(5, 8, 0)
            assertEquals(currentUid, q.current!!.uid)
            q.assertConsistent()

            // A range moved across the current entry, in both directions.
            val r = queue()
            r.set(paths(8), 4)
            r.shuffle = shuffle
            val rUid = r.current!!.uid
            r.move(0, 2, 6)
            assertEquals(rUid, r.current!!.uid)
            r.assertConsistent()
            r.move(6, 8, 0)
            assertEquals(rUid, r.current!!.uid)
            r.assertConsistent()

            // The play order as a sequence of entries is not changed by a move under shuffle.
            if (shuffle) {
                val s = queue()
                s.set(paths(8), 3)
                s.shuffle = true
                val sOrder = s.playUids()
                s.move(1, 4, 4)
                assertEquals(sOrder, s.playUids())
            }
        }
    }

    @Test
    fun addDuringShuffleInsertsIntoPermutation() {
        val q = queue()
        q.set(paths(5), 2)
        q.shuffle = true
        val currentUid = q.current!!.uid
        val before = q.playUids()

        q.add(1, listOf("/new/a", "/new/b"))
        assertEquals(currentUid, q.current!!.uid)
        q.assertConsistent()
        val after = q.playUids()
        assertEquals(7, after.size)
        // Existing entries keep their relative play order.
        assertEquals(before, after.filter { it in before })
        // New entries are placed after the current one, so they are still going to be played.
        val newUids = q.entries.filter { it.path.startsWith("/new/") }.map { it.uid }
        assertEquals(2, newUids.size)
        val currentPosition = after.indexOf(currentUid)
        assertTrue(newUids.all { after.indexOf(it) > currentPosition })

        // Adding to an empty queue makes the first new entry current.
        val empty = queue()
        empty.shuffle = true
        empty.add(0, paths(3))
        assertEquals(0, empty.currentIndex)
        assertEquals(0, empty.shuffleOrder()[0])
        empty.assertConsistent()

        // Adding before the current entry shifts its index but not the entry.
        val shifting = queue()
        shifting.set(paths(3), 1)
        val uid = shifting.current!!.uid
        shifting.add(0, listOf("/x"))
        assertEquals(2, shifting.currentIndex)
        assertEquals(uid, shifting.current!!.uid)
    }

    @Test
    fun outOfRangeArgumentsAreRejected() {
        val q = queue()
        q.set(paths(3), 0)
        assertThrows(IllegalArgumentException::class.java) { q.set(paths(3), 3) }
        assertThrows(IllegalArgumentException::class.java) { q.add(4, paths(1)) }
        assertThrows(IllegalArgumentException::class.java) { q.remove(2, 4) }
        assertThrows(IllegalArgumentException::class.java) { q.move(0, 2, 2) }
        assertThrows(IllegalArgumentException::class.java) { q.jumpTo(3) }
        assertEquals(3, q.entries.size)
    }

    @Test
    fun emptyQueueHasNoNavigation() {
        val q = queue()
        q.repeat = RepeatMode.ALL
        assertEquals(-1, q.currentIndex)
        assertNull(q.autoAdvanceIndex())
        assertNull(q.nextIndex())
        assertNull(q.previousIndex())
        q.shuffle = true
        q.set(emptyList(), 0)
        q.assertConsistent()
    }
}
