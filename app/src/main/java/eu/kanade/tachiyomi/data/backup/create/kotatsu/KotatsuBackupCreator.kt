package eu.kanade.tachiyomi.data.backup.create.kotatsu

import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuBackupIndex
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuBookmarkEntry
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuCategory
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuFavourite
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuHistory
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuSourceBackup
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuTag
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.kotatsuJson
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.kotatsu.KotatsuPublicUrlStore
import eu.kanade.tachiyomi.source.kotatsu.KotatsuUid
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Writes a Kotatsu / Kotatsu Redo `.bk.zip` backup from the data already collected for the
 * Tachiyomi backup.
 *
 * The archive has the same entries as a real Kotatsu backup: `index` (app name and version),
 * `categories`, `favourites`, `history` and an empty `bookmarks` list. Manga and chapter ids are
 * the Kotatsu hashes of the parser name and the url, so Kotatsu keeps the read state when it later
 * fetches the same chapters.
 *
 * Chapters themselves are not part of a Kotatsu backup; Kotatsu re-fetches them and takes the read
 * position from `history.percent`. Manga from sources with no Kotatsu parser are skipped.
 */
class KotatsuBackupCreator(
    private val sources: SourceInfo = AndroidSourceInfo(),
) {

    /** What the creator needs to know about a source. */
    interface SourceInfo {
        /** Parser name Kotatsu stores (for example `AQUAMANGA`), or null if not Kotatsu-backed. */
        fun parserName(sourceId: Long): String?

        /** Public url Kotatsu keeps for the manga, if known. */
        fun publicUrl(sourceId: Long, url: String): String?

        /** Base url of the source, used to build an absolute public url. */
        fun baseUrl(sourceId: Long): String?

        /** Name used only to report a source that was skipped. */
        fun label(sourceId: Long): String
    }

    data class Stats(
        val mangas: Int,
        val categories: Int,
        val readChapters: Int,
        val skippedMangas: Int,
        val skippedSources: Set<String>,
    )

    fun create(backup: Backup, out: OutputStream): Stats {
        val now = System.currentTimeMillis()
        val categories = backup.backupCategories.sortedBy { it.order }
        val categoryIds = categories.mapIndexed { index, category -> category.order to index.toLong() + 1 }.toMap()

        val favourites = mutableListOf<KotatsuFavourite>()
        val history = mutableListOf<KotatsuHistory>()
        val skippedSources = linkedSetOf<String>()
        val usedSources = linkedSetOf<String>()
        var skippedMangas = 0
        var readChapters = 0

        backup.backupManga.forEach { manga ->
            val parserName = sources.parserName(manga.source)
            if (parserName == null) {
                skippedMangas++
                skippedSources += sources.label(manga.source)
                return@forEach
            }

            readChapters += manga.chapters.count { it.read }
            usedSources += parserName
            val sourceBaseUrl = sources.baseUrl(manga.source)
            val relativeUrl = relativeKotatsuUrl(manga.url, sourceBaseUrl)
            val mangaId = KotatsuUid.generate(parserName, relativeUrl)
            val model = toKotatsuManga(manga, mangaId, parserName, relativeUrl)
            val targets = manga.categories.mapNotNull(categoryIds::get).ifEmpty { listOf(0L) }
            targets.forEachIndexed { index, categoryId ->
                favourites += KotatsuFavourite(
                    mangaId = mangaId,
                    categoryId = categoryId,
                    sortKey = index,
                    pinned = false,
                    createdAt = manga.dateAdded.takeIf { it > 0 } ?: now,
                    manga = model,
                )
            }
            historyEntry(manga, mangaId, model, now)?.let { history += it }
        }

        zip(out) { zipStream ->
            writeSection(
                zipStream,
                "index",
                listOf(
                    KotatsuBackupIndex(
                        appId = BuildConfig.APPLICATION_ID,
                        appVersion = BuildConfig.VERSION_CODE,
                        createdAt = now,
                    ),
                ),
            )
            writeSection(zipStream, "history", history)
            writeSection(
                zipStream,
                "categories",
                categories.mapIndexed { index, category ->
                    KotatsuCategory(
                        categoryId = index.toLong() + 1,
                        createdAt = now,
                        sortKey = index,
                        title = category.name,
                    )
                },
            )
            writeSection(zipStream, "favourites", favourites)
            // Reading a bookmark needs an image page id that only Kotatsu's reader has, so this
            // list stays empty instead of holding guessed entries.
            writeSection(zipStream, "bookmarks", emptyList<KotatsuBookmarkEntry>())
            writeSection(
                zipStream,
                "sources",
                usedSources.sorted().mapIndexed { index, name ->
                    KotatsuSourceBackup(source = name, sortKey = index)
                },
            )
        }

        return Stats(
            mangas = favourites.map { it.mangaId }.distinct().size,
            categories = categories.size,
            readChapters = readChapters,
            skippedMangas = skippedMangas,
            skippedSources = skippedSources,
        )
    }

    private fun toKotatsuManga(manga: BackupManga, mangaId: Long, parserName: String, relativeUrl: String): KotatsuManga {
        return KotatsuManga(
            id = mangaId,
            title = manga.title.ifBlank { relativeUrl },
            altTitle = manga.altTitle.orEmpty(),
            url = publicUrl(manga).ifBlank { manga.url.trim() },
            publicUrl = publicUrl(manga),
            rating = -1f,
            nsfw = false,
            coverUrl = manga.thumbnailUrl.orEmpty(),
            state = kotatsuState(manga.status),
            author = manga.author,
            source = parserName,
            tags = manga.genre
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { title ->
                    KotatsuTag(
                        id = KotatsuUid.generate(parserName, "tag:$title"),
                        title = title,
                        key = title.lowercase().replace(' ', '-'),
                        source = parserName,
                    )
                },
        )
    }

    private fun publicUrl(manga: BackupManga): String {
        sources.publicUrl(manga.source, manga.url)?.takeIf { it.isNotBlank() }?.let { return it }
        val url = manga.url
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            return url
        }
        val base = sources.baseUrl(manga.source)?.trimEnd('/').orEmpty()
        return when {
            base.isEmpty() -> url
            url.startsWith("/") -> "$base$url"
            else -> "$base/$url"
        }
    }

    /**
     * One history row for the manga, at the last chapter the user opened.
     *
     * Kotatsu stores the overall progress as a fraction of all chapters, so the row is built from
     * the position of that chapter rather than from its number.
     */
    private fun historyEntry(
        manga: BackupManga,
        mangaId: Long,
        model: KotatsuManga,
        now: Long,
    ): KotatsuHistory? {
        val chapters = manga.chapters
        if (chapters.isEmpty()) return null

        // Yokai stores the newest chapter first (sourceOrder 0), Kotatsu counts from the oldest.
        val newestFirst = chapters.sortedBy { it.sourceOrder }
        val lastReadUrl = manga.history.maxByOrNull { it.lastRead }?.url
        val anchorIndex = newestFirst.indexOfFirst { it.url == lastReadUrl }
            .takeIf { it >= 0 }
            ?: newestFirst.indexOfFirst { it.lastPageRead > 0 && !it.read }
                .takeIf { it >= 0 }
            ?: newestFirst.indexOfFirst { it.read }
        if (anchorIndex < 0) return null

        val anchor = newestFirst[anchorIndex]
        val total = newestFirst.size
        val fromOldest = total - 1 - anchorIndex
        val percent = ((fromOldest + 1).toFloat() / total).coerceIn(0f, 1f)
        val updatedAt = manga.history.maxOfOrNull { it.lastRead }?.takeIf { it > 0 }
            ?: manga.dateAdded.takeIf { it > 0 }
            ?: now
        val createdAt = manga.history.minOfOrNull { it.lastRead }?.takeIf { it > 0 }
            ?: manga.dateAdded.takeIf { it > 0 }
            ?: now

        return KotatsuHistory(
            mangaId = mangaId,
            createdAt = createdAt,
            updatedAt = updatedAt,
            chapterId = KotatsuUid.generate(model.source, relativeKotatsuUrl(anchor.url, sources.baseUrl(manga.source))),
            page = anchor.lastPageRead,
            scroll = 0f,
            percent = percent,
            chapters = total,
            manga = model,
        )
    }

    private fun relativeKotatsuUrl(url: String, baseUrl: String?): String {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return trimmed
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            val base = baseUrl?.trim()?.trimEnd('/')
            if (!base.isNullOrBlank() && trimmed.startsWith(base, ignoreCase = true)) {
                return trimmed.removePrefix(base).trimStart('/').trim()
            }
        }
        return trimmed
    }

    private fun kotatsuState(status: Int): String? = when (status) {
        1 -> "ONGOING"
        2 -> "FINISHED"
        3, 5 -> "ABANDONED"
        4 -> "PAUSED"
        else -> null
    }

    private inline fun zip(out: OutputStream, block: (ZipOutputStream) -> Unit) {
        val zipStream = ZipOutputStream(out)
        block(zipStream)
        zipStream.finish()
        zipStream.flush()
    }

    private inline fun <reified T> writeSection(zip: ZipOutputStream, name: String, value: T) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(kotatsuJson.encodeToString(value).toByteArray())
        zip.closeEntry()
    }
}

/** Reads source details from the sources installed in the app. */
class AndroidSourceInfo(
    private val sourceManager: SourceManager = Injekt.get(),
    private val publicUrlStore: KotatsuPublicUrlStore? = runCatching { Injekt.get<KotatsuPublicUrlStore>() }
        .getOrNull(),
) : KotatsuBackupCreator.SourceInfo {

    override fun parserName(sourceId: Long): String? {
        val source = runCatching { sourceManager.get(sourceId) }.getOrNull()
        val kotatsu = source as? KotatsuCatalogueSource
        if (kotatsu != null) return kotatsu.kotatsuSource.name
        val name = source?.name
        if (!name.isNullOrBlank()) {
            return sourceManager.findKotatsuSource(name)?.kotatsuSource?.name
        }
        return null
    }

    override fun publicUrl(sourceId: Long, url: String): String? = publicUrlStore?.get(sourceId, url)

    override fun baseUrl(sourceId: Long): String? = kotatsuSource(sourceId)?.baseUrl

    override fun label(sourceId: Long): String = runCatching { sourceManager.get(sourceId)?.name }
        .getOrNull()
        ?: sourceId.toString()

    private fun kotatsuSource(sourceId: Long): KotatsuCatalogueSource? =
        runCatching { sourceManager.get(sourceId) }.getOrNull() as? KotatsuCatalogueSource
}
