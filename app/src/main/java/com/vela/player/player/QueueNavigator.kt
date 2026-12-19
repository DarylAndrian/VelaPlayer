package com.vela.player.player

/**
 * Pure queue navigation so shuffle / in-order / repeat can be unit-tested
 * without constructing an ExoPlayer.
 */
object QueueNavigator {
    fun nextId(
        currentId: Long,
        ids: List<Long>,
        mode: PlaybackQueueMode,
        shuffleNextId: Long? = null
    ): Long? {
        if (ids.isEmpty() || mode == PlaybackQueueMode.REPEAT_ONE) return null
        if (mode == PlaybackQueueMode.SHUFFLE) {
            if (ids.size == 1) return null
            shuffleNextId?.takeIf { it != currentId && it in ids }?.let { return it }
            return ids.filter { it != currentId }.randomOrNull()
        }
        if (ids.size == 1) return null
        val index = ids.indexOf(currentId)
        if (index < 0) return ids.first()
        val nextIndex = index + 1
        return if (nextIndex <= ids.lastIndex) ids[nextIndex] else null
    }

    fun previousId(currentId: Long, ids: List<Long>): Long? {
        if (ids.isEmpty()) return null
        if (ids.size == 1) return ids.first()
        val index = ids.indexOf(currentId)
        val previousIndex = if (index <= 0) ids.lastIndex else index - 1
        return ids[previousIndex]
    }

    fun pickShuffleNext(currentId: Long, ids: List<Long>): Long? {
        if (ids.size <= 1) return null
        return ids.filter { it != currentId }.randomOrNull()
    }
}
