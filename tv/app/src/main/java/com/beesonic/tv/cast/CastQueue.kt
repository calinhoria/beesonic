package com.beesonic.tv.cast

/** How a sender app's list maps onto the shared queue. */
object CastQueue {
    /** A sender app can give hundreds of songs, and each one is asked for: this many are queued. */
    const val MAX = 50
    private const val BEFORE = 5

    /** The part of the list around the song at [index], and where that song is in it. */
    fun window(ids: List<String>, index: Int): Pair<List<String>, Int> {
        if (ids.size <= MAX) return ids to index
        val from = (index - BEFORE).coerceIn(0, ids.size - MAX)
        return ids.subList(from, from + MAX) to index - from
    }

    /** Which song of the list the sender means: the numbers it gives do not always agree with the id. */
    fun indexOf(ids: List<String>, index: Int, videoId: String?): Int = when {
        videoId == null -> index
        ids.getOrNull(index) == videoId -> index
        else -> ids.indexOf(videoId)
    }
}
