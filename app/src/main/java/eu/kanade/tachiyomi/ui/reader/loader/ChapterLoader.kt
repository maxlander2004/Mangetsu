package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.util.system.withIOContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.core.archive.util.archiveReader
import yokai.core.archive.util.epubReader
import yokai.i18n.MR
import yokai.util.lang.getString

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val manga: Manga,
    private val source: Source,
) {

    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded.
     */
    suspend fun loadChapter(chapter: ReaderChapter) {
        if (chapterIsReady(chapter)) {
            return
        }

        chapter.state = ReaderChapter.State.Loading
        withIOContext {
            Logger.d { "Loading pages for ${chapter.chapter.name}" }
            var lastError: Throwable? = null
            repeat(2) { attempt ->
                try {
                    val loader = getPageLoader(chapter)
                    chapter.pageLoader = loader

                    val pages = loader.getPages()
                        .onEach { it.chapter = chapter }

                    if (pages.isEmpty()) {
                        throw Exception(context.getString(MR.strings.no_pages_found))
                    }

                    // If the chapter is partially read, set the starting page to the last the user read
                    // otherwise use the requested page.
                    if (!chapter.chapter.read) {
                        chapter.requestedPage = chapter.chapter.last_page_read
                    }

                    chapter.state = ReaderChapter.State.Loaded(pages)
                    lastError = null
                    return@withIOContext
                } catch (e: Throwable) {
                    lastError = e
                    val msg = e.message.orEmpty().lowercase()
                    val retryable = msg.contains("timeout") || msg.contains("resolve host") ||
                        msg.contains("unknownhost") || msg.contains("connection") || msg.contains("unable to")
                    if (attempt == 0 && retryable) {
                        kotlinx.coroutines.delay(1000)
                    } else {
                        chapter.state = ReaderChapter.State.Error(e)
                        throw e
                    }
                }
            }
            if (lastError != null) {
                chapter.state = ReaderChapter.State.Error(lastError!!)
                throw lastError!!
            }
        }
    }

    /**
     * Checks [chapter] to be loaded based on present pages and loader in addition to state.
     */
    private fun chapterIsReady(chapter: ReaderChapter): Boolean {
        return chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private fun getPageLoader(chapter: ReaderChapter): PageLoader {
        val dbChapter = chapter.chapter
        // If the source is only a stub (not registered yet), try to re-link it by name
        // before giving up, so a manga the user already has does not fail to load.
        val sourceManager = runCatching { Injekt.get<SourceManager>() }.getOrNull()
        val resolvedSource = if (source is SourceManager.StubSource && sourceManager != null) {
            sourceManager.findSourceByName(source.name) ?: source
        } else {
            source
        }
        val isDownloaded = downloadManager.isChapterDownloaded(dbChapter, manga, skipCache = true)
        return when {
            isDownloaded -> DownloadPageLoader(chapter, manga, resolvedSource, downloadManager, downloadProvider)
            resolvedSource is HttpSource -> HttpPageLoader(chapter, resolvedSource)
            resolvedSource is SourceManager.StubSource -> error(context.getString(MR.strings.source_not_installed))
            resolvedSource is LocalSource -> resolvedSource.getFormat(chapter.chapter).let { format ->
                when (format) {
                    is LocalSource.Format.Directory -> DirectoryPageLoader(format.file)
                    is LocalSource.Format.Archive -> ArchivePageLoader(format.file.archiveReader(context))
                    is LocalSource.Format.Epub -> EpubPageLoader(format.file.epubReader(context))
                }
            }
            else -> error(context.getString(MR.strings.source_not_installed))
        }
    }
}
