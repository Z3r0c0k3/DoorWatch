package dev.frontconsole.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DoorWatchTest {
    private val pin = "ab".repeat(32)
    private val origin = "https://192.0.2.4:8767"
    private val token = "dummy_".repeat(6)
    private val code = "$origin#$pin.$token"

    @Test fun separatesPrivatePairingDataAndChecksAllPartsWhenUnlocking() {
        val client = DoorWatchClient.parse("  $code  ")
        assertEquals(origin, client.origin)
        assertTrue(client.matches(code))
        assertFalse(client.matches(code + "x"))
        assertFalse(client.matches(code.replace(pin, "0".repeat(64))))
        assertFalse(client.matches(code.replace(origin, "https://example.org")))
        assertFalse(client.toString().contains(token))
        assertEquals("https://example.org", DoorWatchClient.parse("https://example.org#.$token").origin)
    }

    @Test fun rejectsInsecureAmbiguousAndMalformedOrigins() {
        val invalid = listOf("http://example.org", "https://user@example.org", "https://example.org/other",
            "https://example.org?a=b", "https://example.org:0", "https://example.org:65536",
            "https://example.org:", "https://example.org#other", "https://example.org\\@attacker.test")
        for (address in invalid) {
            assertTrue(address, runCatching { DoorWatchClient.parse("$address#$pin.$token") }.isFailure)
        }
        val client = DoorWatchClient.parse(code)
        assertFalse(client.matches(code + "\nX: 1"))
        assertFalse(client.matches("$origin#abc.$token"))
        assertFalse(client.matches("$origin#$pin."))
        assertFalse(client.matches("$origin#$token"))
    }

    @Test fun onlyAnnouncesNewAutomaticChangesWithNoReconnectReplay() {
        val initial = DoorWatchStatus.parse(JSONObject("""{
          "type":"state","mode":"auto","status":"clear","armed":false,
          "presence":null,"mode_event_id":null,"owner_name":"사용자"
        }"""))
        assertNull(initial.presence)
        val active = initial.copy(armed = true, modeEvent = "one", automatic = true)
        assertNull(active.notification(null))
        assertNull(active.notification(active))
        assertNull(active.copy(automatic = false).notification(initial))
        assertEquals("[경계 활성화] 사용자님 환영합니다.", active.notification(initial))
        val away = active.copy(armed = false, modeEvent = "two")
        assertTrue(away.notification(active)!!.startsWith("[경계 해제]"))
        val alarm = active.copy(status = "person", reason = "gap")
        assertTrue(alarm.alarm)
        assertFalse(alarm.copy(armed = false).alarm)
        assertEquals("문틈 변화 감지", alarm.cameraLabel)
    }

    @Test fun addsOneWidgetWithoutMovingOrOverwritingUserShortcuts() {
        val original = defaultInfrastructure()
        val slot = requireNotNull(doorWatchSlot(original))
        assertEquals("doorwatch", slot.kind)
        assertEquals(4, slot.row)
        assertEquals(2, slot.width)
        assertNull(doorWatchSlot(original + slot))
        val shortcuts = List(4) { WidgetEntity(pageId = "pc", kind = "shortcut",
            col = it, row = 4, width = 1, height = 1) }
        assertEquals(1, doorWatchSlot(original + shortcuts.take(3))?.width)
        assertNull(doorWatchSlot(original + shortcuts))
    }

    @Test fun matchesServerCodesAndKeepsWarningsOutOfRedAlerts() {
        fun snapshot(status: String, code: String?, reason: String? = null, armed: Boolean = true) =
            DoorWatchStatus.parse(JSONObject().put("type", "state").put("mode", "auto")
                .put("status", status).put("armed", armed).put("code", code).put("reason", reason))
        val green = snapshot("clear", "green")
        val yellow = snapshot("clear", "yellow", "door")
        val red = snapshot("person", "red", "gap")
        val black = snapshot("offline", "black")
        val idle = snapshot("clear", "idle", armed = false)
        assertEquals(DoorWatchCode.GREEN, green.code)
        assertEquals(DoorWatchCode.YELLOW, yellow.code)
        assertEquals(DoorWatchCode.RED, red.code)
        assertEquals(DoorWatchCode.BLACK, black.code)
        assertEquals(DoorWatchCode.IDLE, idle.code)
        assertEquals(DoorWatchCode.YELLOW, snapshot("person", null, "door").code)
        assertEquals(DoorWatchCode.RED, snapshot("person", null, "person").code)
        assertEquals(DoorWatchCode.BLACK, snapshot("starting", null).code)
        assertTrue(red.alarm)
        for (state in listOf(green, yellow, black, idle, red.copy(armed = false))) assertFalse(state.alarm)
        assertTrue(yellow.notice(green, green.code)!!.contains("Code Yellow"))
        assertNull(yellow.notice(yellow, yellow.code))
        assertNull(red.notice(yellow, yellow.code))
        assertTrue(black.notice(red, red.code)!!.contains("Code Black"))
        assertTrue(green.notice(null, black.code)!!.contains("Code Green"))
        assertNull(green.notice(null, null))
    }

    @Test fun invalidModeIsRejectedBeforeNetworkAccess() {
        assertThrows(IllegalArgumentException::class.java) { DoorWatchClient.parse(code).setMode("other") }
    }
}
