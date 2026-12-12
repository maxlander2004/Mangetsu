package eu.kanade.tachiyomi.ui.migration

data class MigrationMangaItem(
    val mangaId: Long,
    val title: String,
    val thumbnailUrl: String?,
    val sourceId: Long,
    val kotatsuSourceKey: String?,
)

data class MigrationSourceGroup(
    val sourceId: Long,
    val sourceName: String,
    val kotatsuSourceKey: String?,
    val mangaCount: Int,
    val mangas: List<MigrationMangaItem>,
)

fun groupLibraryForMigration(
    mangas: List<MigrationMangaItem>,
    sourceNameResolver: (sourceId: Long, kotatsuKey: String?) -> String,
): List<MigrationSourceGroup> {
    return mangas
        .groupBy { it.sourceId }
        .map { (sourceId, items) ->
            val firstKey = items.firstOrNull()?.kotatsuSourceKey
            MigrationSourceGroup(
                sourceId = sourceId,
                sourceName = sourceNameResolver(sourceId, firstKey),
                kotatsuSourceKey = firstKey,
                mangaCount = items.size,
                mangas = items.sortedBy { it.title.lowercase() },
            )
        }
        .sortedBy { it.sourceName.lowercase() }
}

data class MigrationRequest(
    val sourceMangaIds: List<Long>,
    val targetSourceId: Long,
    val targetKotatsuSourceKey: String? = null,
)

data class MigrationProgress(
    val currentIndex: Int,
    val totalCount: Int,
    val currentTitle: String,
    val succeededCount: Int,
    val failedTitles: List<String>,
    val isDone: Boolean = false,
)

class SourceMigrationRunner(
    private val migrateSingleManga: suspend (
        mangaId: Long,
        targetSourceId: Long,
        targetKotatsuSourceKey: String?,
    ) -> Result<Unit>,
) {
    suspend fun run(
        request: MigrationRequest,
        onProgress: suspend (MigrationProgress) -> Unit,
    ) {
        val total = request.sourceMangaIds.size
        var succeeded = 0
        val failed = mutableListOf<String>()

        request.sourceMangaIds.forEachIndexed { index, mangaId ->
            onProgress(
                MigrationProgress(
                    currentIndex = index + 1,
                    totalCount = total,
                    currentTitle = "Manga #$mangaId",
                    succeededCount = succeeded,
                    failedTitles = failed.toList(),
                    isDone = false,
                ),
            )

            val result = migrateSingleManga(
                mangaId,
                request.targetSourceId,
                request.targetKotatsuSourceKey,
            )
            if (result.isSuccess) {
                succeeded++
            } else {
                failed.add("Manga #$mangaId")
            }
        }

        onProgress(
            MigrationProgress(
                currentIndex = total,
                totalCount = total,
                currentTitle = "",
                succeededCount = succeeded,
                failedTitles = failed.toList(),
                isDone = true,
            ),
        )
    }
}
