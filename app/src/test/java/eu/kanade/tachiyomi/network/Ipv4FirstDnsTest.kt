package eu.kanade.tachiyomi.network

import java.net.InetAddress
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Ipv4FirstDnsTest {

    @Test
    fun sortsIpv4First() {
        val v6 = InetAddress.getByName("2001:db8::1")
        val v4 = InetAddress.getByName("1.2.3.4")
        val result = Ipv4FirstDns.sortIpv4First(listOf(v6, v4))
        assertEquals(v4, result[0])
        assertEquals(v6, result[1])
    }

    @Test
    fun preservesOrderWithinGroups() {
        val a = InetAddress.getByName("1.1.1.1")
        val b = InetAddress.getByName("2.2.2.2")
        val result = Ipv4FirstDns.sortIpv4First(listOf(a, b))
        assertEquals(listOf(a, b), result)
    }

    @Test
    fun isIpv4Check() {
        assertTrue(Ipv4FirstDns.isIpv4(InetAddress.getByName("1.2.3.4")))
        org.junit.jupiter.api.Assertions.assertFalse(Ipv4FirstDns.isIpv4(InetAddress.getByName("::1")))
    }
}
