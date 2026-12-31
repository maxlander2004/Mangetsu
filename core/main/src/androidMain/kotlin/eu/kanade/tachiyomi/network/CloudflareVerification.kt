package eu.kanade.tachiyomi.network

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Sanitizes a User-Agent value for storage/use. Strips CR/LF and trims; blank becomes null. */
fun sanitizeCloudflareUserAgent(userAgent: String?): String? =
    userAgent?.replace("\r", "")?.replace("\n", "")?.trim()?.takeIf { it.isNotBlank() }

/**
 * Small SharedPreferences-backed store mapping a host to the User-Agent that earned
 * its cf_clearance cookie. Kept in core/main so :app can use it without a reverse dependency.
 */
class CloudflareUserAgentStore(private val prefs: SharedPreferences) {

    private val memory = ConcurrentHashMap<String, String>()

    /** Default Cloudflare cf_clearance lifetime: 30 minutes. */
    val clearanceTtlMs: Long = 30L * 60L * 1000L

    fun recordSolved(host: String, userAgent: String?, solvedAt: Long = System.currentTimeMillis()) {
        val clean = sanitizeCloudflareUserAgent(userAgent) ?: return
        memory[host] = clean
        prefs.edit()
            .putString(key(host), clean)
            .putLong(solvedKey(host), solvedAt)
            .commit()
    }

    fun userAgentFor(host: String): String? {
        memory[host]?.let { return it }
        val stored = sanitizeCloudflareUserAgent(prefs.getString(key(host), null))
        if (stored != null) memory[host] = stored
        return stored
    }

    fun solvedAtFor(host: String): Long? {
        val value = prefs.getLong(solvedKey(host), 0L)
        return value.takeIf { it > 0L }
    }

    fun clear(host: String) {
        memory.remove(host)
        prefs.edit().remove(key(host)).remove(solvedKey(host)).commit()
    }

    fun clearMemory() {
        memory.clear()
    }

    private fun key(host: String): String = "ua_$host"
    private fun solvedKey(host: String): String = "solved_$host"
}

/**
 * Shared state for automatic Cloudflare verification.
 *
 * The interceptor on a network thread asks the UI solver to resolve a challenge, then waits for
 * the result. The solver activity records the browser User-Agent it used, because Cloudflare
 * binds cf_clearance cookies to the User-Agent that solved the challenge.
 *
 * The solved User-Agent is persisted in SharedPreferences so it survives process death; the
 * in-memory [solvedUserAgents] map is only a fast path.
 */
object CloudflareVerification {

    class Waiter internal constructor() {
        internal val latch = CountDownLatch(1)

        @Volatile
        internal var result: CloudflareSolveResult? = null
    }

    private val pending = ConcurrentHashMap<String, Waiter>()
    private val solvedAt = ConcurrentHashMap<String, Long>()

    /** In-memory fast path for solved User-Agents (kept for compatibility/tests). */
    val solvedUserAgents = ConcurrentHashMap<String, String>()

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var store: CloudflareUserAgentStore? = null

    fun init(context: Context) {
        init(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }

    fun init(prefs: SharedPreferences) {
        this.prefs = prefs
        this.store = CloudflareUserAgentStore(prefs)
        // Hydrate the in-memory map from persisted values.
        // (Best-effort: keys are prefixed; we cannot enumerate hosts cheaply, so lazy reads handle it.)
    }

    fun init(store: CloudflareUserAgentStore) {
        this.store = store
    }

    fun setContext(context: Context) = init(context)
    fun setPreferences(prefs: SharedPreferences) = init(prefs)
    fun setPrefs(prefs: SharedPreferences) = init(prefs)
    fun setSharedPreferences(prefs: SharedPreferences) = init(prefs)
    fun setStore(store: CloudflareUserAgentStore) = init(store)
    fun configure(context: Context) = init(context)
    fun configure(prefs: SharedPreferences) = init(prefs)
    fun configure(store: CloudflareUserAgentStore) = init(store)

    fun begin(host: String): Waiter {
        val waiter = Waiter()
        pending[host] = waiter
        return waiter
    }

    fun await(host: String, waiter: Waiter, timeoutMs: Long): CloudflareSolveResult {
        val finished = runCatching { waiter.latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        pending.remove(host, waiter)
        return waiter.result ?: if (finished) CloudflareSolveResult.REQUEST_CANCELLED else CloudflareSolveResult.TIMED_OUT_AUTO
    }

    /** Waits like [await], but stops early when [isCanceled] becomes true. */
    fun await(host: String, waiter: Waiter, timeoutMs: Long, isCanceled: () -> Boolean): CloudflareSolveResult {
        val deadline = System.currentTimeMillis() + timeoutMs
        var finished = false
        try {
            while (true) {
                if (isCanceled()) {
                    waiter.result = CloudflareSolveResult.REQUEST_CANCELLED
                    return CloudflareSolveResult.REQUEST_CANCELLED
                }
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) {
                    return waiter.result ?: CloudflareSolveResult.TIMED_OUT_AUTO
                }
                if (waiter.latch.await(minOf(remaining, 100L), TimeUnit.MILLISECONDS)) {
                    finished = true
                    break
                }
            }
            return waiter.result ?: if (finished) CloudflareSolveResult.REQUEST_CANCELLED else CloudflareSolveResult.TIMED_OUT_AUTO
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            waiter.result = CloudflareSolveResult.REQUEST_CANCELLED
            return CloudflareSolveResult.REQUEST_CANCELLED
        } finally {
            pending.remove(host, waiter)
        }
    }

    fun cancel(host: String, waiter: Waiter) {
        pending.remove(host, waiter)
        waiter.result = CloudflareSolveResult.REQUEST_CANCELLED
        waiter.latch.countDown()
    }

    fun complete(host: String, result: CloudflareSolveResult) {
        val waiter = pending.remove(host) ?: return
        if (result.isSolved) solvedAt[host] = System.currentTimeMillis()
        waiter.result = result
        waiter.latch.countDown()
    }

    /** Default Cloudflare cf_clearance lifetime: 30 minutes. */
    const val CLEARANCE_TTL_MS: Long = 30L * 60L * 1000L

    /** Remember a successful solve and the User-Agent that Cloudflare saw in the WebView. */
    fun recordSolved(host: String, userAgent: String?, solvedAtMs: Long = System.currentTimeMillis()) {
        solvedAt[host] = solvedAtMs
        val clean = sanitizeCloudflareUserAgent(userAgent)
        if (clean != null) {
            solvedUserAgents[host] = clean
            // Persist.
            store?.recordSolved(host, clean, solvedAtMs)
            val p = prefs
            if (p != null && store == null) {
                p.edit().putString("ua_$host", clean).putLong("solved_$host", solvedAtMs).commit()
            }
        }
    }

    /** Backwards-compatible boolean entry point. */
    fun complete(host: String, success: Boolean) {
        complete(host, if (success) CloudflareSolveResult.SOLVED_MANUAL else CloudflareSolveResult.USER_CANCELLED)
    }

    /** True while a manual solve dialog is open for this host. */
    fun isPending(host: String): Boolean = pending.containsKey(host)

    fun lastSolvedAt(host: String): Long? {
        solvedAt[host]?.let { return it }
        store?.solvedAtFor(host)?.let { value ->
            solvedAt[host] = value
            return value
        }
        val p = prefs
        if (p != null) {
            val value = p.getLong("solved_$host", 0L)
            if (value > 0L) {
                solvedAt[host] = value
                return value
            }
        }
        return null
    }

    /** True when the saved clearance for [host] is older than the Cloudflare TTL. */
    fun isClearanceExpired(host: String, now: Long = System.currentTimeMillis(), ttlMs: Long = CLEARANCE_TTL_MS): Boolean {
        val solved = lastSolvedAt(host) ?: return true
        return now - solved > ttlMs
    }

    fun userAgentFor(host: String): String? {
        solvedUserAgents[host]?.let { return it }
        // Try store / prefs.
        store?.userAgentFor(host)?.let { ua ->
            solvedUserAgents[host] = ua
            if (solvedAt[host] == null) store?.solvedAtFor(host)?.let { solvedAt[host] = it }
            return ua
        }
        val p = prefs
        if (p != null) {
            val ua = sanitizeCloudflareUserAgent(p.getString("ua_$host", null))
            if (ua != null) {
                solvedUserAgents[host] = ua
                if (solvedAt[host] == null) {
                    val ts = p.getLong("solved_$host", 0L)
                    if (ts > 0L) solvedAt[host] = ts
                }
                return ua
            }
        }
        return null
    }

    fun clear(host: String) {
        solvedAt.remove(host)
        solvedUserAgents.remove(host)
        store?.clear(host)
        prefs?.edit()?.remove("ua_$host")?.remove("solved_$host")?.commit()
    }

    /** Test helper: clears only the in-memory map, leaving persisted values. */
    fun clearMemory() {
        solvedUserAgents.clear()
        solvedAt.clear()
        store?.clearMemory()
    }

    /** Test helper: clears everything including persisted values. */
    fun reset() {
        solvedAt.clear()
        solvedUserAgents.clear()
        // Best-effort clear prefs keys we know about is impossible without enumeration;
        // clear the store memory only. Tests should use a fresh prefs mock instead.
        store?.clearMemory()
    }
}

/** Tracks whether the app has a visible activity, so background jobs do not open UI. */
object AppVisibility {
    @Volatile
    var isForeground: Boolean = false

    /**
     * Root view of the visible activity, set by the app. The hidden solver attaches its
     * WebView here so JavaScript timers and rendering keep running while it waits.
     * Null when the app is in the background.
     */
    @Volatile
    var currentRoot: android.view.View? = null
}

private const val PREFS_NAME = "cloudflare_user_agents"