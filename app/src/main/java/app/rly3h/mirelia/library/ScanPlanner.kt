package app.rly3h.mirelia.library

/** What identifies an indexed file's content without reading it: a change in either means the file changed. */
data class FileKey(val mtimeSec: Long, val sizeBytes: Long)

/**
 * The outcome of comparing the index with MediaStore: [toRead] needs its tags read (new, changed
 * or selected for a re-read), [toDelete] holds the indexed paths that are gone, and [unchanged]
 * needs nothing.
 */
data class ScanPlan(
    val toRead: List<DiscoveredFile>,
    val toDelete: List<String>,
    val unchanged: List<DiscoveredFile>,
)

object ScanPlanner {
    /**
     * Compares [existing] (indexed path to key) with [discovered] by exact path. Files in
     * [reread] are read even when their key is unchanged. A path that [discovered] repeats
     * counts once, at its first occurrence.
     */
    fun plan(
        existing: Map<String, FileKey>,
        discovered: List<DiscoveredFile>,
        reread: Set<String> = emptySet(),
    ): ScanPlan {
        val toRead = ArrayList<DiscoveredFile>()
        val unchanged = ArrayList<DiscoveredFile>()
        val seen = HashSet<String>(discovered.size)
        for (file in discovered) {
            if (!seen.add(file.path)) continue
            val key = existing[file.path]
            if (key == null || key != FileKey(file.mtimeSec, file.sizeBytes) || file.path in reread) {
                toRead += file
            } else {
                unchanged += file
            }
        }
        return ScanPlan(toRead, existing.keys.filter { it !in seen }, unchanged)
    }
}
