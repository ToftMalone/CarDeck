package com.cardeck.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiAddressTest {
    @Test fun adressesLocales() {
        listOf("192.168.0.10", "10.0.0.1", "172.16.0.5", "172.31.255.1", "169.254.1.1").forEach { assertTrue(it, WifiAddress.isLocal(it)) }
    }

    @Test fun adressesRefusees() {
        listOf(
            "pirate.example.com", "8.8.8.8", "172.32.0.1", "192.169.0.1", "localhost", "127.0.0.1", "0.0.0.0",
            "192.168.0", "192.168.0.10.5", "192.168.0.256", "192.168.0.-1", "", "::1", "0x0A.0.0.1", "1922.168.0.1",
            // Zéros en tête : lus en octal par certains systèmes (172.016 → 172.14, adresse publique).
            "172.016.0.1", "192.168.000.010", "010.0.0.1",
        ).forEach { assertFalse(it, WifiAddress.isLocal(it)) }
    }

    @Test fun adresseSansResolution() {
        assertEquals(listOf(192, 168, 0, 10), WifiAddress.inet("192.168.0.10")!!.address.map { it.toInt() and 0xFF })
        org.junit.Assert.assertNull(WifiAddress.inet("8.8.8.8"))
        org.junit.Assert.assertNull(WifiAddress.inet("172.016.0.1"))
    }

    @Test fun portEtAdresse() {
        assertEquals("192.168.0.10" to 35000, WifiAddress.parse("192.168.0.10:35000"))
        assertEquals("192.168.0.10" to 35000, WifiAddress.parse("192.168.0.10"))
        assertNull(WifiAddress.parse("192.168.0.10:0"))
        assertNull(WifiAddress.parse("192.168.0.10:70000"))
        assertNull(WifiAddress.parse("pirate.example.com:35000"))
    }

    @Test fun memeSousReseau() {
        fun a(s: String) = java.net.InetAddress.getByName(s)
        assertTrue(WifiAddress.sameSubnet(a("192.168.0.123"), 24, a("192.168.0.10")))
        assertFalse(WifiAddress.sameSubnet(a("192.168.1.123"), 24, a("192.168.0.10")))
        assertTrue(WifiAddress.sameSubnet(a("10.1.2.3"), 8, a("10.200.0.1")))
        assertFalse(WifiAddress.sameSubnet(a("10.1.2.3"), 32, a("10.1.2.4")))
        assertFalse(WifiAddress.sameSubnet(a("fe80::1"), 64, a("192.168.0.10")))
    }
}
