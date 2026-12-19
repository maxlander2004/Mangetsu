package eu.kanade.tachiyomi.source.bundle

import eu.kanade.tachiyomi.source.bundle.ParserBundleUpdateWorker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ParserBundleNotificationTest {

    @Test
    fun listsChangedSources() {
        assertEquals(
            "Updated: MangaDex, Manganato",
            ParserBundleUpdateWorker.notificationText(listOf("MangaDex", "Manganato")),
        )
    }

    @Test
    fun fallsBackWhenNoNames() {
        assertEquals(
            "Sources updated. Changes apply automatically.",
            ParserBundleUpdateWorker.notificationText(emptyList()),
        )
    }
}
