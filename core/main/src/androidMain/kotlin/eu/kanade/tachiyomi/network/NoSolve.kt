package eu.kanade.tachiyomi.network

import java.util.concurrent.atomic.AtomicBoolean

object NoSolve {
    private val active = ThreadLocal<Boolean>()

    private val globalActive = AtomicBoolean(false)

    fun enter() { active.set(true) }
    fun exit() { active.remove() }
    fun isActive(): Boolean = active.get() == true || globalActive.get()

    fun enterGlobal() { globalActive.set(true) }
    fun exitGlobal() { globalActive.set(false) }
    fun isGlobalActive(): Boolean = globalActive.get()

    inline fun <T> run(block: () -> T): T {
        enter()
        try { return block() } finally { exit() }
    }

    inline fun <T> runGlobal(block: () -> T): T {
        enterGlobal()
        try { return block() } finally { exitGlobal() }
    }
}
