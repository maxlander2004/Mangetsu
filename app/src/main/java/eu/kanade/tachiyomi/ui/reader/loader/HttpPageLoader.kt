package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderImageProxyRules
import eu.kanade.tachiyomi.ui.reader.ReaderPreloadRules
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.system.ImageUtil
import eu.kanade.tachiyomi.util.system.connectivityManager
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.jvm.Volatile
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Loader used to load chapters from an online source.
 *
 * When a chapter opens, every page of that chapter joins the queue in page order and loads
 * behind the reader. The page on screen always goes first, and a page shows as soon as its image
 * is ready. The reader loads one chapter at a time: leaving the chapter cancels what is left.
 */
class HttpPageLoader(
    private val chapter: ReaderChapter,
    private val source: HttpSource,
    private val chapterCache: ChapterCache = Injekt.get(),
    private val preferences: PreferencesHelper = Injekt.get(),
) : PageLoader() {

    override val isLocal: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The page loads of this chapter: page order, no page twice, and the cancel switch.
     */
    private val pageQueue = ChapterPageQueue()

    /**
     * Wakes a free worker when a page joins the queue.
     */
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)

    // The whole chapter preloads by default. Data saver keeps a single page of look-ahead.
    private val dataSaver = preferences.dataSaver().get()

    private val context = preferences.context

    private var initialQueueDone = false

    init {
        repeat(MAX_PARALLEL_LOADS) {
            scope.launchIO { loadQueuedPages() }
        }
    }

    /**
     * Takes pages from the queue and loads them, one at a time per worker.
     */
    private suspend fun loadQueuedPages() {
        while (currentCoroutineContext().isActive) {
            val index = pageQueue.takeNext()
            if (index == null) {
                if (pageQueue.isCancelled()) return
                // Nothing to load now. Wait for the next page that joins the queue.
                wakeUp.receive()
                continue
            }

            // A free worker can take the next page too.
            wakeUp.trySend(Unit)

            try {
                chapter.pages?.getOrNull(index)?.let { loadPageImage(it) }
            } finally {
                pageQueue.markDone(index)
            }
        }
    }

    /**
     * Recycles this loader, stops every page load that did not end yet and clears the queue.
     */
    override fun recycle() {
        super.recycle()
        pageQueue.cancel()
        scope.cancel()

        // Cache current page list progress for online chapters to allow a faster reopen
        chapter.pages?.let { pages ->
            launchIO {
                try {
                    // Convert to pages without reader information
                    val pagesToSave = pages.map { Page(it.index, it.url, it.imageUrl) }
                    chapterCache.putPageListToCache(chapter.chapter, pagesToSave)
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        throw e
                    }
                }
            }
        }
    }

    /**
     * Returns the page list for a chapter. It tries to return the page list from the local cache,
     * otherwise fallbacks to network.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val pages = try {
            chapterCache.getPageListFromCache(chapter.chapter)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            source.getPageList(chapter.chapter)
        }
        return pages.mapIndexed { index, page ->
            // Don't trust sources and use our own indexing
            ReaderPage(index, page.url, page.imageUrl)
        }
    }

    /**
     * Puts the page that the reader shows first, and queues the rest of the chapter behind it.
     * This call does not return until the viewer stops it, so it should be launched.
     */
    override suspend fun loadPage(page: ReaderPage) = withIOContext {
        val imageUrl = page.imageUrl

        // Check if the image has been deleted
        if (page.status is Page.State.Ready && imageUrl != null && !chapterCache.isImageInCache(imageUrl)) {
            page.status = Page.State.Queue
        }

        // Automatically retry failed pages when subscribed to this page
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }

        updateQueue(page)
        if (page.status is Page.State.Queue) {
            pageQueue.requestNow(page.index)
            wakeUp.trySend(Unit)
        }

        suspendCancellableCoroutine<Nothing> { }
    }

    /**
     * Queues the pages that should load for this chapter, following the network policy.
     */
    private fun updateQueue(page: ReaderPage) {
        val pages = page.chapter.pages ?: return
        val unmetered = !context.connectivityManager.isActiveNetworkMetered
        val lookAhead = ReaderPreloadRules.lookAheadCount(dataSaver)

        if (!initialQueueDone) {
            initialQueueDone = true
            val indexes = if (ReaderPreloadRules.shouldPreloadWholeChapter(unmetered, dataSaver)) {
                pages.indices.toList()
            } else {
                ReaderPreloadRules.mobileQueueIndexes(page.index, pages.size, lookAhead)
            }
            pageQueue.openChapter(indexes) { index ->
                val chapterPage = pages.getOrNull(index) ?: return@openChapter true
                chapterPage.status is Page.State.Ready || isImageCached(chapterPage)
            }
            wakeUp.trySend(Unit)
            return
        }

        // On metered networks only a small window ahead of the reader is kept.
        if (!ReaderPreloadRules.shouldPreloadWholeChapter(unmetered, dataSaver)) {
            val indexes = ReaderPreloadRules.mobileQueueIndexes(page.index, pages.size, lookAhead)
            pageQueue.addPages(indexes) { index ->
                val chapterPage = pages.getOrNull(index) ?: return@addPages true
                chapterPage.status is Page.State.Ready || isImageCached(chapterPage)
            }
            pageQueue.retainAhead(page.index, lookAhead)
            wakeUp.trySend(Unit)
        }
    }

    private fun isImageCached(page: ReaderPage): Boolean =
        page.imageUrl?.let { chapterCache.isImageInCache(it) } ?: false

    /**
     * Retries a page. This method is only called from user interaction on the viewer.
     */
    override fun retryPage(page: ReaderPage) {
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }
        pageQueue.requestNow(page.index)
        wakeUp.trySend(Unit)
    }

    /**
     * Loads the page, retrieving the image URL and downloading the image if necessary.
     * Downloaded images are stored in the chapter cache.
     *
     * @param page the page whose source image has to be downloaded.
     */
    private suspend fun loadPageImage(page: ReaderPage) {
        try {
            if (page.imageUrl.isNullOrEmpty()) {
                page.status = Page.State.LoadPage
                page.imageUrl = source.getImageUrl(page)
            }
            val originalUrl = page.imageUrl!!

            // Decide whether the source needs custom headers. If it does, do not use the proxy.
            val customHeaders = source.headers.names().any {
                !it.equals("User-Agent", ignoreCase = true)
            }
            val useProxy = ReaderImageProxyRules.shouldUseProxy(customHeaders) &&
                ReaderImageProxyRules.isPlainImageUrl(originalUrl)
            val urlsToTry = if (useProxy) {
                listOf(ReaderImageProxyRules.proxyUrl(originalUrl), originalUrl)
            } else {
                listOf(originalUrl)
            }

            var lastError: Throwable? = null
            for (url in urlsToTry) {
                page.imageUrl = url
                try {
                    if (!chapterCache.isImageInCache(url)) {
                        page.status = Page.State.DownloadImage
                        val imageResponse = source.getImage(page)
                        // Never cache a Cloudflare challenge page or any other non-image response.
                        val peek = runCatching { imageResponse.peekBody(64) }.getOrNull()
                        val isImage = peek?.let { runCatching { ImageUtil.findImageType { it.byteStream() } }.getOrNull() } != null
                        if (!isImage) {
                            imageResponse.close()
                            chapterCache.removeImageFromCache(url)
                            throw java.io.IOException("Source returned a non-image response instead of a page image")
                        }
                        chapterCache.putImageToCache(url, imageResponse)
                    }

                    page.stream = { chapterCache.getImageFile(url).inputStream() }
                    page.status = Page.State.Ready
                    lastError = null
                    break
                } catch (e: Throwable) {
                    chapterCache.removeImageFromCache(url)
                    lastError = e
                    if (e is CancellationException) {
                        throw e
                    }
                    // Try the next URL, usually the original one.
                }
            }

            if (lastError != null) {
                page.imageUrl = originalUrl
                throw lastError
            }
        } catch (e: Throwable) {
            page.status = Page.State.Error
            if (e is CancellationException) {
                throw e
            }
        }
    }

    companion object {
        /**
         * Pages that load at the same time: the page on screen and one page read-ahead. Two
         * requests keep the chapter ahead of the reader without flooding the source.
         */
        const val MAX_PARALLEL_LOADS = 2

        fun shouldPreloadWholeChapter(isMetered: Boolean, dataSaver: Boolean): Boolean =
            ReaderPreloadRules.shouldPreloadWholeChapter(isMetered, dataSaver)

        fun lookAheadCount(dataSaver: Boolean): Int =
            ReaderPreloadRules.lookAheadCount(dataSaver)

        fun mobileQueueIndexes(currentIndex: Int, totalPages: Int, lookAhead: Int): List<Int> =
            ReaderPreloadRules.mobileQueueIndexes(currentIndex, totalPages, lookAhead)

        fun proxyImageUrl(originalUrl: String): String =
            ReaderImageProxyRules.proxyUrl(originalUrl)

        fun shouldUseImageProxy(hasCustomHeaders: Boolean): Boolean =
            ReaderImageProxyRules.shouldUseProxy(hasCustomHeaders)
    }
}
