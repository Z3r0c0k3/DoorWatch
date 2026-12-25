package dev.frontconsole.launcher

import org.junit.Assert.*
import org.junit.Test

class DoorWatchLoginTest {
    @Test fun alwaysUsesTheLocalTlsService() {
        listOf("192.168.1.20", "http://192.168.1.20:8765", "wss://192.168.1.20:8767/ws")
            .forEach { assertEquals("https://192.168.1.20:8767", DoorWatchLogin.origin(it)) }
        listOf("https://example.org", "8.8.8.8", "127.0.0.1", "192.168.2.1#bad",
            "10.0.0.3:8080", "user@10.0.0.3", "192.168.256.1", "file://10.0.0.3").forEach {
            assertTrue(runCatching { DoorWatchLogin.origin(it) }.isFailure)
        }
    }
}
