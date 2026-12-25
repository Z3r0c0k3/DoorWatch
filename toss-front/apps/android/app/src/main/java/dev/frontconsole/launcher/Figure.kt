package dev.frontconsole.launcher

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal enum class Daypart(val start: Int, val label: String, val line: String) {
    DAWN(0, "새벽", "조금 더 잘까요?"),
    MORNING(6, "아침", "좋은 아침이에요!"),
    LUNCH(11, "점심", "점심 맛있게 먹어요"),
    AFTERNOON(14, "낮", "쭉 기지개 켜 봐요"),
    EVENING(17, "초저녁", "오늘도 수고했어요"),
    NIGHT(20, "밤", "편안한 밤 보내세요");

    fun greeting(kind: Figure): String = if (kind != Figure.ELLEN) line else when (this) {
        DAWN -> "아직 안 자? 나도 졸려…"
        MORNING -> "좋은 아침. 잘 잤어?"
        LUNCH -> "점심 먹으러 갈까?"
        AFTERNOON -> "잠깐만 쉬었다 하자."
        EVENING -> "왔어? 오늘도 고생했어."
        NIGHT -> "잘 자. 내일 또 봐."
    }

    companion object {
        fun at(hour: Int) = entries.last { hour >= it.start }
    }
}

internal enum class Figure(val label: String) {
    ELLEN("엘렌 조"), ORBIT("우주곰"), FOX("아기 여우"), CUSTOM("내 모델")
}

internal val LocalFigure = compositionLocalOf { FigureModel() }

internal fun draftFile(context: Context, id: String) =
    File(context.cacheDir, "preview-${UUID.fromString(id)}.glb")

// Only pass the file ID over Binder. Never transfer multi-megabyte models in a Bundle.
internal data class FigureModel(
    val kind: Figure = Figure.ELLEN,
    val customId: String? = null,
    val draft: String? = null,
    val fullBody: Boolean = false
) {
    private fun modelFile(context: Context, id: String) =
        File(context.filesDir, "figure-${UUID.fromString(id)}.glb")

    fun bytes(context: Context): ByteArray = when (kind) {
        Figure.CUSTOM -> (draft?.let { draftFile(context, it) }
            ?: modelFile(context, requireNotNull(customId))).readBytes()
        else -> context.assets.open("figures/${kind.name.lowercase()}.glb").use { it.readBytes() }
    }

    suspend fun save(context: Context, repo: ConsoleRepository, voiceEnabled: Boolean) = withContext(Dispatchers.IO) {
        if (kind != Figure.CUSTOM || draft == null) {
            repo.setFigure(copy(draft = null), voiceEnabled)
        } else {
            // Publish a complete file before switching preferences. Keep the old choice on failure.
            val id = UUID.randomUUID().toString()
            val file = modelFile(context, id)
            draftFile(context, draft).copyTo(file)
            repo.setFigure(FigureModel(Figure.CUSTOM, id, fullBody = fullBody), voiceEnabled)
            customId?.let { modelFile(context, it).delete() }
        }
    }
}
