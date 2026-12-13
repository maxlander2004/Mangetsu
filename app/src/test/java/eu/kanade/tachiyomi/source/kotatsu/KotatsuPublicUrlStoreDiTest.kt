package eu.kanade.tachiyomi.source.kotatsu

import android.app.Application
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import uy.kohesive.injekt.api.get
import yokai.core.di.appModule

class KotatsuPublicUrlStoreDiTest {

    @AfterEach
    fun tearDown() {
        runCatching { stopKoin() }
    }

    @Test
    fun injektResolvesKotatsuPublicUrlStore() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        val app = mockk<Application>(relaxed = true)
        every { app.getSharedPreferences(any(), any()) } returns prefs
        every { app.applicationContext } returns app

        startKoin { modules(appModule(app)) }

        val store = uy.kohesive.injekt.Injekt.get<KotatsuPublicUrlStore>()
        assertNotNull(store)
    }
}