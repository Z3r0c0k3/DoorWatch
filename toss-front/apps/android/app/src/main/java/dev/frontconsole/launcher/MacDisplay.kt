package dev.frontconsole.launcher

import org.json.JSONObject
import java.util.UUID

internal enum class MacScreen(val key: String, val label: String) {
    BUILTIN("builtin", "내장"), RIGHT("right", "오른쪽")
}

internal data class MacDisplay(
    val enabled: Boolean, val main: MacScreen?, val builtin: Boolean, val right: Boolean
) {
    fun available(screen: MacScreen) = when (screen) {
        MacScreen.BUILTIN -> builtin
        MacScreen.RIGHT -> right
    }

    companion object {
        // This capability is optional. Invalid data must not break media keys or clipboard sync.
        fun parse(json: JSONObject?): MacDisplay? {
            val enabled = json?.opt("enabled") as? Boolean ?: return null
            val builtin = json.opt("builtin") as? Boolean ?: return null
            val right = json.opt("right") as? Boolean ?: return null
            val main = when (json.opt("main")) {
                "builtin" -> if (builtin) MacScreen.BUILTIN else return null
                "right" -> if (right) MacScreen.RIGHT else return null
                "other" -> null
                else -> return null
            }
            return MacDisplay(enabled, main, builtin, right)
        }
    }
}

// A Mac may have one in-flight change, independent of the PC selected for media keys.
internal sealed class DisplayChange(val until: Long) {
    class Pending(val target: MacScreen, now: Long) : DisplayChange(now + 8_000) {
        val id = UUID.randomUUID().toString()
        fun command(): JSONObject = JSONObject().put("id", id).put("action", "display_${target.key}")

        fun onPoll(display: MacDisplay?, body: JSONObject, now: Long): DisplayChange = when {
            display?.enabled != true -> Finished("제어 꺼짐", now)
            !display.available(target) -> Finished("연결 끊김", now)
            body.opt("ack_id") != id || body.opt("ack_ok") !is Boolean -> this
            body.getBoolean("ack_ok") && display.main == target -> Finished("전환 완료", now, success = true)
            else -> Finished("전환 실패", now)
        }
    }
    class Finished(val message: String, now: Long, val success: Boolean = false) : DisplayChange(now + 3_000)
}
