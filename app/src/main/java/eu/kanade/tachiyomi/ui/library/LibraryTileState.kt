package eu.kanade.tachiyomi.ui.library

/**
 * The state shown on a library tile.
 *
 * - [UNREAD]: scanned and has unread chapters (shows unread badge).
 * - [SCANNED_EMPTY]: scanned and fully read (no badge).
 * - [UNSCANNED]: never scanned (shows cloud icon).
 * - [FAILED]: last scan failed (shows "!" icon).
 */
enum class LibraryTileState {
    UNREAD,
    SCANNED_EMPTY,
    UNSCANNED,
    FAILED,
}

/**
 * Pure rules for library tile state and the related filters. Kept free of Android types so it is
 * easy to unit test.
 */
object LibraryTileStateRules {
    fun state(lastFetch: Long, unread: Int, failed: Boolean): LibraryTileState = when {
        failed -> LibraryTileState.FAILED
        lastFetch <= 0L -> LibraryTileState.UNSCANNED
        unread > 0 -> LibraryTileState.UNREAD
        else -> LibraryTileState.SCANNED_EMPTY
    }

    fun isUnscanned(lastFetch: Long): Boolean = lastFetch <= 0L

    fun isFailed(failed: Boolean): Boolean = failed

    fun isFullyRead(lastFetch: Long, unread: Int, failed: Boolean): Boolean =
        lastFetch > 0L && unread == 0 && !failed

    fun iconText(state: LibraryTileState): String? = when (state) {
        LibraryTileState.UNSCANNED -> "\u2601"
        LibraryTileState.FAILED -> "!"
        else -> null
    }

    fun label(state: LibraryTileState): String? = when (state) {
        LibraryTileState.UNSCANNED -> "Not scanned"
        LibraryTileState.FAILED -> "Scan failed"
        else -> null
    }

    fun matchesFilter(state: LibraryTileState, filter: LibraryTileFilter): Boolean = when (filter) {
        LibraryTileFilter.NOT_SCANNED -> state == LibraryTileState.UNSCANNED
        LibraryTileFilter.SCAN_FAILED -> state == LibraryTileState.FAILED
        LibraryTileFilter.FULLY_READ -> state == LibraryTileState.SCANNED_EMPTY
        LibraryTileFilter.ALL -> true
    }
}

enum class LibraryTileFilter {
    ALL,
    NOT_SCANNED,
    SCAN_FAILED,
    FULLY_READ,
}
