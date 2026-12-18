package eu.kanade.tachiyomi.source.kotatsu

import eu.kanade.tachiyomi.network.HttpException
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadableErrorTest {

    @Test
    fun connectExceptionMessage() {
        val e = java.net.ConnectException("Connection refused")
        val msg = e.toReadableMessage(networkAvailable = true)
        assertTrue(msg.contains("Could not connect to"))
        assertTrue(msg.contains("server refused or dropped"))
    }

    @Test
    fun noInternetOnlyWhenOffline() {
        val e = java.net.UnknownHostException("Unable to resolve host example.com")
        val offline = e.toReadableMessage(networkAvailable = false)
        val online = e.toReadableMessage(networkAvailable = true)
        org.junit.jupiter.api.Assertions.assertEquals("No internet connection", offline)
        assertTrue(online.contains("could not be found"))
    }

    @Test
    fun socketReset() {
        val e = java.net.SocketException("Connection reset")
        val msg = e.toReadableMessage(networkAvailable = true)
        assertTrue(msg.contains("was reset"))
    }

    @Test
    fun sslHandshake() {
        val e = javax.net.ssl.SSLHandshakeException("PKIX path building failed")
        val msg = e.toReadableMessage(networkAvailable = true)
        assertTrue(msg.contains("Secure connection"))
        assertTrue(msg.contains("certificate not trusted"))
        assertTrue(msg.contains("date and time"))
    }

    @Test
    fun http410() {
        val e = HttpException(410)
        val msg = e.toReadableMessage(networkAvailable = true)
        assertTrue(msg.contains("410")) { msg }
        assertTrue(msg.contains("removed")) { msg }
    }

    @Test
    fun http403() {
        val e = HttpException(403)
        val msg = e.toReadableMessage(networkAvailable = true)
        assertTrue(msg.contains("Cloudflare"))
        assertTrue(msg.contains("WebView"))
    }

    @Test
    fun http429() {
        val e = HttpException(429)
        val msg = e.toReadableMessage(networkAvailable = true)
        assertTrue(msg.contains("Too many requests"))
    }

    @Test
    fun detailMessageSkipsExceptionPrefix() {
        val e = Exception("underlying readable")
        val dm = e.detailMessage()
        org.junit.jupiter.api.Assertions.assertEquals("underlying readable", dm)
    }
}
