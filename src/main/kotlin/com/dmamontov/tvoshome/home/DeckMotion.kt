package com.dmamontov.tvoshome

/** Track destinations instead of sampling a View halfway through an animation. */
internal class DeckMotion {
    private var slot = RESET
    private var titled = false

    fun shifted() {
        // Removal cancelled the animator and changed its starting position.
        slot = RESET
    }

    fun move(relative: Int, closeAll: Boolean): Int {
        // TvGrid.deck assigns the same translation, scale and alpha to all
        // cards ahead of the selected one. The scroll view carries them.
        val next = minOf(relative, 1)
        val title = relative == 0 && !closeAll
        var changes = if (slot != next) CARD else 0
        if (slot == RESET || (slot > 0) != (next > 0)) changes = changes or BADGE
        if (titled != title) changes = changes or TITLE
        slot = next
        titled = title
        return changes
    }

    companion object {
        const val CARD = 1
        const val BADGE = 2
        const val TITLE = 4
        private const val RESET = Int.MIN_VALUE
    }
}
