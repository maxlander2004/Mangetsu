package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context

object SourceHealthStore {
    private const val PREFS = "mangetsu_source_health"
    private const val KEY = "unhealthy"

    fun isUnhealthy(context: Context, sourceId: Long): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY, emptySet())?.contains(sourceId.toString()) == true

    fun setUnhealthy(context: Context, sourceId: Long, unhealthy: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val updated = (prefs.getStringSet(KEY, emptySet()) ?: emptySet()).toMutableSet()
        if (unhealthy) updated.add(sourceId.toString()) else updated.remove(sourceId.toString())
        prefs.edit().putStringSet(KEY, updated).apply()
    }
}