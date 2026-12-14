package com.cinemesh.core.domain

import com.cinemesh.core.model.TitleKind

/**
 * One row of a library grid: a single title, or a whole series folded into one card.
 *
 * Twenty-four episodes of one show are one thing to a person choosing what to watch, not
 * twenty-four near-identical posters; the episodes are one tap further in.
 */
sealed interface LibraryEntry {
    val key: String

    data class Single(val item: LibraryItem) : LibraryEntry {
        override val key: String get() = item.mediaId.value
    }

    data class Series(val title: String, val episodes: List<LibraryItem>) : LibraryEntry {
        override val key: String get() = seriesKey(title)

        /** Episodes in watching order: season, then episode, then title. */
        val ordered: List<LibraryItem>
            get() = episodes.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }, { it.title }))

        val seasons: List<Int> get() = episodes.mapNotNull { it.season }.distinct().sorted()

        /**
         * What "play" means for a series: the episode most recently started and not finished, else
         * the one after the furthest finished one, else the first.
         */
        val next: LibraryItem
            get() {
                val inOrder = ordered
                inOrder.lastOrNull { it.resumeAtMs != null && !it.isFinished() }?.let { return it }
                val furthestDone = inOrder.indexOfLast { it.isFinished() }
                return inOrder.getOrNull(furthestDone + 1) ?: inOrder.first()
            }

        /** The newest episode decides where the series sits in a "recently added" grid. */
        val addedAtMs: Long get() = episodes.maxOf { it.addedAtMs }

        val isPlayable: Boolean get() = episodes.any { it.isPlayable }
    }
}

/** A stable key for one series, independent of which episode is listed first. */
fun seriesKey(title: String): String = "series:" + title.lowercase().filter { it.isLetterOrDigit() }

/** True for an episode watched to within its last few minutes. */
fun LibraryItem.isFinished(): Boolean {
    val duration = durationMs ?: return false
    val at = resumeAtMs ?: return false
    return duration > 0 && at >= duration - FINISHED_MARGIN_MS.coerceAtMost(duration / 10)
}

private const val FINISHED_MARGIN_MS = 3 * 60_000L

object LibraryGrouping {

    /**
     * Folds episodes of the same show into [LibraryEntry.Series], keeping the order of [items]:
     * a series appears where its first episode would have.
     */
    fun group(items: List<LibraryItem>): List<LibraryEntry> {
        val bySeries = items
            .filter { it.isEpisodic() }
            .groupBy { seriesKey(it.title) }
        val emitted = HashSet<String>()
        val out = ArrayList<LibraryEntry>(items.size)
        for (item in items) {
            if (!item.isEpisodic()) {
                out += LibraryEntry.Single(item)
                continue
            }
            val key = seriesKey(item.title)
            val episodes = bySeries[key].orEmpty()
            if (episodes.size < 2) {
                out += LibraryEntry.Single(item)
            } else if (emitted.add(key)) {
                out += LibraryEntry.Series(item.title, episodes)
            }
        }
        return out
    }

    private fun LibraryItem.isEpisodic(): Boolean = kind == TitleKind.EPISODE || episode != null
}
