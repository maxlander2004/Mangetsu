package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupSource

/**
 * Pure helpers for deciding whether a backup source is available locally.
 *
 * Kept separate from Android so the rule can be unit tested.
 */
object BackupSourceCompatibility {

    /**
     * Counts the backup sources that are not available locally, matching by id first
     * and then by name (so a renamed or forked source still counts as known).
     */
    fun countUnknownSources(
        backupSources: List<BackupSource>,
        installedSourceIds: Set<Long>,
        installedSourceNames: Set<String>,
    ): Int = backupSources.count { source ->
        source.sourceId !in installedSourceIds &&
            source.name !in installedSourceNames &&
            source.name.isNotBlank()
    } +
        // Blank-named sources with an unknown id also count.
        backupSources.count { source ->
            source.sourceId !in installedSourceIds &&
                source.name.isBlank()
        }
}
