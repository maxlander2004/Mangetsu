package eu.kanade.tachiyomi.data.updater

object AppUpdatePromptTracker {
    fun shouldPrompt(lastPromptedVersion: String, newVersion: String): Boolean =
        lastPromptedVersion != newVersion
}