package eu.kanade.tachiyomi.ui.setting

import eu.kanade.tachiyomi.ui.setting.controllers.SettingsGeneralController
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class SettingsGeneralControllerTest {

    @Test
    fun `data used summary works with no activity attached`() {
        val summary = SettingsGeneralController().dataUsedSummary()
        assertNotNull(summary)
    }
}
