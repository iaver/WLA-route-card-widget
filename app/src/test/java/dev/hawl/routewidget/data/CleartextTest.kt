package dev.hawl.routewidget.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleartextTest {
    @Test
    fun localAddressesDoNotWarn() {
        listOf(
            "http://homeassistant.local:8123", "homeassistant:8123", "http://192.168.1.5:8123",
            "http://10.0.2.2:18123", "http://172.20.0.3", "http://100.101.1.2:8123", "http://ha.lan",
            "http://localhost:8123", "http://[fd00::5]:8123", "https://ha.example.com", "",
        ).forEach { assertFalse(it, isCleartextToRemote(it)) }
    }

    @Test
    fun remoteHttpWarns() {
        listOf("http://ha.example.com", "ha.example.com:8123", "http://203.0.113.7:8123", "http://172.32.0.1")
            .forEach { assertTrue(it, isCleartextToRemote(it)) }
    }
}
