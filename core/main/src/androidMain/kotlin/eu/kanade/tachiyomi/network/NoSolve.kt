package eu.kanade.tachiyomi.network

object NoSolve {
    private val active = ThreadLocal<Boolean>()

    fun enter() { active.set(true) }
    fun exit() { active.remove() }
    fun isActive(): Boolean = active.get() == true

    inline fun <T> run(block: () -> T): T {
        enter()
        try { return block() } finally { exit() }
    }
}