package dev.frontconsole.launcher

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

private const val MAX_VOICE_BYTES = 2 * 1024 * 1024
private const val CAPTION_LENGTH = 16
private val voiceKey = Regex("[a-z0-9_]{1,80}")
private val versionKey = Regex("[a-f0-9-]{36}")

private fun voiceIndex(context: Context) =
    context.getSharedPreferences("figure_voice_index", Context.MODE_PRIVATE)

private fun recordingFile(context: Context, id: String, version: String?): File {
    require(voiceKey.matches(id))
    val suffix = version?.takeIf { versionKey.matches(it) } ?: "missing"
    return File(context.noBackupFilesDir, "figure-voice-$id-$suffix.audio")
}

internal fun figureVoiceOverride(context: Context, id: String): File =
    recordingFile(context, id, voiceIndex(context).getString(id, null))

internal fun figureVoiceCaption(context: Context, id: String): String? =
    if (figureVoiceOverride(context, id).isFile) voiceIndex(context).getString("$id.caption", null) else null

private class VoiceFileError(message: String) : Exception(message)

// Test the local copy with Android's player. A provider's name, MIME type and size are advisory.
private fun checkRecording(file: File) {
    val player = MediaPlayer()
    try {
        file.inputStream().use { player.setDataSource(it.fd) }
        player.prepare()
        val tracks = player.trackInfo
        if (tracks.none { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO } ||
            tracks.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO }) {
            throw VoiceFileError("음성만 담긴 파일을 선택해 주세요.")
        }
        if (player.duration.toLong() !in 1L..REACTION_MS) {
            throw VoiceFileError("재생 길이를 확인할 수 있는 3.2초 이내의 음성을 선택해 주세요.")
        }
    } catch (_: IOException) {
        throw VoiceFileError("재생할 수 없는 음성이에요. MP3, M4A 또는 WAV 파일로 시도해 주세요.")
    } finally {
        player.release()
    }
}

private suspend fun copyRecording(context: Context, draft: File, uri: Uri) {
    if (uri.scheme != "content") throw VoiceFileError("파일 선택 앱에서 음성을 선택해 주세요.")
    val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
    input.use {
        draft.outputStream().use { output ->
            val buffer = ByteArray(32 * 1024)
            var size = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) throw IOException()
                size += read
                if (size > MAX_VOICE_BYTES) throw VoiceFileError("2MiB 이하의 음성을 선택해 주세요.")
                output.write(buffer, 0, read)
            }
            if (size == 0) throw VoiceFileError("빈 파일이에요. 다른 음성을 선택해 주세요.")
            output.fd.sync()
        }
    }
    checkRecording(draft)
}

// Publish the private copy and caption together. A failed selection never replaces the old clip.
private suspend fun updateRecording(context: Context, id: String, uri: Uri?, caption: String?) {
    val index = voiceIndex(context)
    val oldVersion = index.getString(id, null)
    val oldCaption = index.getString("$id.caption", null)
    val version = uri?.let { UUID.randomUUID().toString() }
    val draft = version?.let { recordingFile(context, id, it) }
    var published = false
    try {
        if (uri != null && draft != null) copyRecording(context, draft, uri)
        currentCoroutineContext().ensureActive()
        published = index.edit().putString(id, version).putString("$id.caption", caption).commit()
        if (!published) {
            // A failed synchronous commit can still have changed the in-memory preferences.
            index.edit().putString(id, oldVersion).putString("$id.caption", oldCaption).apply()
            throw IOException()
        }
        if (oldVersion != null) recordingFile(context, id, oldVersion).delete()
    } finally {
        if (!published) draft?.delete()
    }
}

private data class VoiceLine(val label: String, val text: String) {
    val id = ellenVoiceId(text)
}

private fun Reaction.voiceLabel() = when (this) {
    Reaction.HELLO -> "인사"
    Reaction.CURIOUS -> "궁금할 때"
    Reaction.SURPRISE -> "놀랐을 때"
    Reaction.CHEER -> "응원"
}

@Composable
internal fun FigureVoiceLibrary(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val player = LocalFigureVoice.current
    val scope = rememberCoroutineScope()
    DisposableEffect(player) {
        player.stop()
        onDispose { player.stop() }
    }
    val lines = remember {
        Reaction.entries.flatMap { reaction ->
            reaction.ellen.map { VoiceLine(reaction.voiceLabel(), it) }
        }
    }
    val groups = remember(lines) { lines.groupBy { it.label } }
    val ids = remember(lines) { lines.mapNotNull { it.id }.toSet() }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var caption by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var reset by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<Pair<String, String>?>(null) }
    var custom by remember { mutableStateOf<Map<String, String?>?>(null) }
    LaunchedEffect(busy) {
        if (busy == null) {
            custom = withContext(Dispatchers.IO) {
                ids.filter { figureVoiceOverride(context, it).isFile }
                    .associateWith { figureVoiceCaption(context, it) }
            }
        }
    }

    fun save(id: String, uri: Uri?, replacement: String? = null) {
        if (busy != null || id !in ids) return
        busy = id
        reset = null
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    updateRecording(context, id, uri, replacement)
                }
                custom = if (uri == null) custom.orEmpty() - id else custom.orEmpty() + (id to replacement)
            } catch (e: CancellationException) {
                throw e
            } catch (e: VoiceFileError) {
                error = id to e.message.orEmpty()
            } catch (_: Exception) {
                error = id to "음성을 변경하지 못했어요. 파일과 저장 공간을 확인해 주세요."
            } finally {
                busy = null
            }
        }
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        val id = pending
        pending = null
        if (id != null && uri != null) save(id, uri, caption.trim().takeIf { it.isNotEmpty() })
        caption = ""
    }
    fun choose(id: String) {
        if (busy != null || pending != null) return
        pending = id
        editing = null
        error = null
        reset = null
        try {
            picker.launch(arrayOf("audio/*"))
        } catch (_: Exception) {
            pending = null
            error = id to "음성 파일을 선택할 앱을 열 수 없어요."
        }
    }

    ConsoleDialog("대사별 음성", onClose) {
        item {
            Text("터치 대사를 누르면 미리 들어요. 교체할 파일을 고르면 음성과 대사가 이 기기에 바로 저장돼요.",
                color = Tokens.text, fontSize = 15.sp, lineHeight = 22.sp)
            Text("3.2초 이내 · 2MiB 이하 · MP3, M4A, WAV 등",
                color = Tokens.subdued, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
        groups.forEach { (title, group) ->
            item {
                Text(title, Modifier.padding(top = 16.dp, bottom = 6.dp).semantics { heading() },
                    color = Tokens.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            items(group, key = { it.text }) { line ->
                val id = line.id ?: return@items
                val replaced = id in custom.orEmpty()
                val enabled = busy == null && pending == null && custom != null
                Row(Modifier.fillMaxWidth().background(Tokens.cardAlt, RoundedCornerShape(16.dp))
                    .padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "미리 듣기") {
                            player.play(line.text)
                        }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("▶", color = Tokens.accent, fontSize = 14.sp)
                        Column(Modifier.padding(start = 10.dp)) {
                            val source = when {
                                busy == id -> "저장 중"
                                replaced -> "내 음성 파일"
                                else -> "기본 음성"
                            }
                            Text(source, fontSize = 12.sp,
                                color = if (replaced) Tokens.success else Tokens.subdued)
                            Text(custom?.get(id) ?: line.text, color = Tokens.text, fontSize = 15.sp,
                                lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (replaced) TextButton(onClick = { player.stop(); reset = id }, enabled = enabled) {
                        Text("복원", color = Tokens.subdued)
                    }
                    TextButton(onClick = {
                        player.stop()
                        caption = custom?.get(id).orEmpty()
                        editing = id
                    }, enabled = enabled) {
                        Text("교체", color = Tokens.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
                error?.takeIf { it.first == id }?.let { (_, message) ->
                    Text(message, Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = Tokens.danger, fontSize = 14.sp)
                }
            }
        }
    }
    lines.firstOrNull { it.id != null && it.id == editing }?.let { line ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("대사와 음성 교체") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("음성에 맞춰 대사를 바꿀 수 있어요. 비워 두면 ‘${line.text}’로 표시돼요.")
                    OutlinedTextField(caption, { value ->
                        if (value.length <= CAPTION_LENGTH) caption = value.filterNot { it.isISOControl() }
                    }, label = { Text("대사 (선택)") }, placeholder = { Text(line.text) },
                        singleLine = true, supportingText = { Text("${caption.length} / ${CAPTION_LENGTH}자") })
                    Text("음성 파일을 선택하면 바로 저장돼요.")
                }
            },
            confirmButton = { TextButton({ choose(requireNotNull(line.id)) }) { Text("음성 선택") } },
            dismissButton = { TextButton({ editing = null }) { Text("취소") } }
        )
    }
    lines.firstOrNull { it.id != null && it.id == reset }?.let { line ->
        AlertDialog(
            onDismissRequest = { reset = null },
            title = { Text("기본 대사와 음성으로 복원할까요?") },
            text = { Text("‘${line.text}’로 돌아가요. 앱에 저장한 사본만 삭제하고 원본 파일은 그대로 남겨요.") },
            confirmButton = { TextButton({ save(requireNotNull(line.id), null) }) { Text("복원") } },
            dismissButton = { TextButton({ reset = null }) { Text("취소") } }
        )
    }
}
