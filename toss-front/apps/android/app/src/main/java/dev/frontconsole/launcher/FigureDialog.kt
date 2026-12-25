package dev.frontconsole.launcher

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.util.UUID

@Composable
internal fun FigureDialog(saved: FigureModel, repo: ConsoleRepository, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(saved.kind) }
    var fullBody by rememberSaveable { mutableStateOf(saved.fullBody) }
    val savedVoice = LocalVoiceEnabled.current
    var voiceEnabled by rememberSaveable { mutableStateOf(savedVoice) }
    var showVoices by rememberSaveable { mutableStateOf(false) }
    var draft by remember { mutableStateOf<String?>(null) }
    DisposableEffect(draft) {
        val temp = draft?.let { draftFile(context, it) }
        onDispose { temp?.delete() }
    }
    var pose by rememberSaveable { mutableStateOf(Daypart.at(LocalTime.now().hour)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val model = saved.copy(
        kind = selected,
        draft = if (selected == Figure.CUSTOM) draft else null,
        fullBody = selected == Figure.ELLEN && fullBody
    )
    var ready by remember(model) { mutableStateOf<Boolean?>(null) }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            message = null
            try {
                draft = withContext(Dispatchers.IO) {
                    val bytes = readFigure(context, uri)
                    UUID.randomUUID().toString().also { draftFile(context, it).writeBytes(bytes) }
                }
                selected = Figure.CUSTOM
            } catch (error: IllegalArgumentException) {
                message = error.message
            } catch (_: java.io.IOException) {
                message = "미리볼 공간이 부족해요."
            } finally {
                busy = false
            }
        }
    }
    fun chooseFile() {
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            message = "파일 선택 앱이 필요해요."
        }
    }
    val narrow = LocalConfiguration.current.screenWidthDp < 462
    val previewHeight = if (LocalConfiguration.current.screenHeightDp < 720) 176.dp else 240.dp
    ConsoleDialog("피규어 바꾸기", { if (!busy) onDismiss() }, "적용하기", ready == true && !busy,
        onConfirm = {
            scope.launch {
                busy = true
                try {
                    model.save(context, repo, voiceEnabled)
                    onDismiss()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    message = "저장하지 못했어요. 저장 공간을 확인해 주세요."
                } finally {
                    busy = false
                }
            }
        }) {
        item {
            Box(Modifier.fillMaxWidth().height(previewHeight).clip(RoundedCornerShape(22.dp))) {
                FigureCard(model, pose, onLoaded = { ready = it })
            }
            Column(Modifier.fillMaxWidth().padding(top = 14.dp).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Figure.entries.chunked(if (narrow) 2 else 4).forEach { kinds ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        kinds.forEach { kind ->
                            Option(kind.label, selected == kind, !busy) {
                                message = null
                                if (kind == Figure.CUSTOM && draft == null && saved.customId == null) chooseFile()
                                else selected = kind
                            }
                        }
                    }
                }
            }
            if (selected == Figure.ELLEN) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Option("상반신", !fullBody, !busy) { fullBody = false }
                    Option("전신", fullBody, !busy) { fullBody = true }
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("엘렌 보이스", color = Tokens.text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text("터치하거나 말 걸기를 누를 때만 재생해요.",
                            color = Tokens.subdued, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                    Switch(checked = voiceEnabled, onCheckedChange = { voiceEnabled = it }, enabled = !busy,
                        modifier = Modifier.semantics { contentDescription = "엘렌 보이스" })
                }
                TextButton({ showVoices = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("대사별 음성 · 미리 듣기 및 교체", color = Tokens.accent)
                }
            } else if (selected == Figure.CUSTOM) {
                TextButton(onClick = { chooseFile() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("다른 GLB 파일 선택", color = Tokens.accent)
                }
            } else {
                Text("내 모델에서 16MiB 이하의 GLB를 불러올 수 있어요.",
                    Modifier.padding(top = 8.dp), color = Tokens.subdued, fontSize = 13.sp)
            }
            val error = if (ready == false) "표시할 수 없는 모델이에요. 다른 피규어를 골라 주세요." else message
            if (error != null) Text(error, color = Tokens.danger, fontSize = 14.sp)
            Text("시간대별 미리보기", Modifier.padding(top = 16.dp, bottom = 8.dp),
                color = Tokens.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Daypart.entries.chunked(if (narrow) 3 else 6).forEach { parts ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        parts.forEach { part -> Option(part.label, part == pose, !busy) { pose = part } }
                    }
                }
            }
            val end = Daypart.entries.getOrNull(pose.ordinal + 1)?.start ?: 24
            Text("%02d시부터 %02d시까지 · 홈에서는 자동으로 바뀌어요".format(pose.start, end),
                Modifier.padding(top = 8.dp), color = Tokens.subdued, fontSize = 13.sp)
        }
    }
    if (showVoices) FigureVoiceLibrary { showVoices = false }
}

@Composable
private fun RowScope.Option(text: String, chosen: Boolean, enabled: Boolean, select: () -> Unit) {
    Box(Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(14.dp))
        .background(if (chosen) Tokens.tint else Tokens.cardAlt)
        .selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = select),
        contentAlignment = Alignment.Center) {
        Text(text, fontSize = 15.sp, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
            color = if (chosen) Tokens.accent else Tokens.subdued)
    }
}
