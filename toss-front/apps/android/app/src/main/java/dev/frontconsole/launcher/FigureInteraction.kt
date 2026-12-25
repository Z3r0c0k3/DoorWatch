package dev.frontconsole.launcher

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

internal val Figure.interactive get() = this == Figure.ELLEN || this == Figure.CUSTOM

internal const val REACTION_MS = 3200L

internal enum class Reaction(val ellen: List<String>, val other: List<String>) {
    HELLO(listOf("아, 왔어?", "안녕. 기다렸어.", "또 보네. 반가워."),
        listOf("반가워요!", "오늘도 만났네요.", "여기 있어요!")),
    CURIOUS(listOf("응? 나 불렀어?", "뭐 재밌는 거 있어?", "할 말이라도 있어?"),
        listOf("무슨 일이에요?", "오늘 뭐 했어요?", "저 불렀어요?")),
    SURPRISE(listOf("앗, 깜짝이야.", "잠깐, 간지러워!", "어라? 언제 왔어?"),
        listOf("우와, 깜짝이야!", "앗, 간지러워요.", "어라? 언제 왔어요?")),
    CHEER(listOf("조금만 더 힘내.", "끝나면 간식 먹자.", "응원은 해 줄게."),
        listOf("같이 힘내요!", "잘하고 있어요.", "조금만 더 해 봐요!"))
}

internal data class Reply(val motion: Reaction, val line: String)

internal fun nextReply(kind: Figure, last: Reaction?, random: Random = Random.Default): Reply {
    val motion = Reaction.entries.filterNot { it == last }.random(random)
    val lines = if (kind == Figure.ELLEN) motion.ellen else motion.other
    return Reply(motion, lines.random(random))
}

@Stable
internal class FigureConversation(
    private val kind: Figure,
    private val onEllenTouch: (String) -> String = { it }
) {
    private var last: Reaction? = null
    var reply by mutableStateOf<Reply?>(null)
        private set

    fun touch() {
        val next = nextReply(kind, last)
        last = next.motion
        // Audio is event-driven. Recomposition, timers and entering a screen
        // must never trigger a greeting or repeat an earlier reply.
        reply = if (kind == Figure.ELLEN) next.copy(line = onEllenTouch(next.line)) else next
    }

    fun finish() { reply = null }
}

@Composable
internal fun rememberConversation(model: FigureModel): FigureConversation {
    val voice = LocalFigureVoice.current
    val enabled by rememberUpdatedState(LocalVoiceEnabled.current)
    val context = LocalContext.current.applicationContext
    val conversation = remember(model, voice) {
        FigureConversation(model.kind) { line ->
            if (enabled) voice.play(line)
            ellenVoiceId(line)?.let { figureVoiceCaption(context, it) } ?: line
        }
    }
    LaunchedEffect(conversation, conversation.reply) {
        if (conversation.reply != null) {
            delay(REACTION_MS)
            conversation.finish()
        }
    }
    return conversation
}

// Optional camera controls exist only on the dedicated digital figure screen.
internal data class Orbit(
    val yaw: Float = 0f, val zoom: Float = 1f, val spinning: Boolean = false,
    val reset: Int = 0, val pitch: Float = 0f
) {
    fun drag(degrees: Float, magnification: Float, elevation: Float = 0f) = copy(
        yaw = (yaw + degrees) % 360f,
        pitch = (pitch + elevation).coerceIn(-90f, 90f),
        zoom = (zoom * magnification).coerceIn(.8f, 2.2f),
        spinning = false
    )

    fun front() = Orbit(reset = reset + 1)

    // Shared by the orthographic camera and the turntable under the figure.
    // Leave space for the projection of the feet and tail at steep angles.
    val pitchRadians get() = Math.toRadians(pitch.toDouble())
    fun halfHeight(aspect: Double, ellen: Boolean): Double {
        val height = if (ellen) max(35.0 + 10.0 * abs(sin(pitchRadians)), 38.0 / aspect)
                     else max(1.05, 1.16 / aspect)
        return height / zoom
    }
}

// The pitch tangent stays perpendicular to the camera offset even at either
// pole, where a fixed world-up vector would make lookAt degenerate.
internal class CameraBasis(yaw: Double, pitch: Double) {
    private val sinYaw = sin(yaw)
    private val cosYaw = cos(yaw)
    val upY = cos(pitch)
    val y = sin(pitch)
    val x = -sinYaw * upY
    val z = cosYaw * upY
    val upX = sinYaw * y
    val upZ = -cosYaw * y
}

internal fun chooseClip(names: List<String>, pose: Daypart, reaction: Reaction?): Int {
    if (names.isEmpty()) return -1
    val idle = names.indexOfFirst { it.equals(pose.name, true) }.takeIf { it >= 0 }
        ?: (pose.ordinal % names.size)
    if (reaction == null || names.size == 1) return idle
    val named = names.indexOfFirst { it.equals(reaction.name, true) }
    if (named != -1) return named
    // An imported model may use arbitrary names. Pick an alternative to the idle clip.
    return (idle + 1 + reaction.ordinal % (names.size - 1)) % names.size
}
