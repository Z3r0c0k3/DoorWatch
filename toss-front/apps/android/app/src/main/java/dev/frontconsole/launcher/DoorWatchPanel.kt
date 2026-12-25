package dev.frontconsole.launcher

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun DoorWatchCard() {
    val watch = LocalDoorWatch.current ?: return
    val state = watch.status
    val color = when {
        watch.problem != null || state?.alarm == true || state?.status == "offline" -> Tokens.danger
        state?.armed == true -> Tokens.success
        state == null -> Tokens.accent
        else -> Tokens.subdued
    }
    val label = when {
        state?.alarm == true || state?.status == "offline" -> state.cameraLabel
        state?.mode == "auto" -> "자동 · " + watch.label
        else -> watch.label
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val compact = maxWidth < 144.dp
        val iconSize = if (maxWidth < 205.dp) 36.dp else 44.dp
        Row(Modifier.padding(horizontal = if (compact) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (!compact) {
                Box(Modifier.size(iconSize)
                    .background(color.copy(alpha = .12f), CircleShape), contentAlignment = Alignment.Center) {
                    Glyph(Symbol.SHIELD, color)
                }
                Spacer(Modifier.width(9.dp))
            }
            Column(horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start) {
                Text("DoorWatch", color = Tokens.text, fontWeight = FontWeight.Bold, maxLines = 1,
                    fontSize = if (compact) 12.sp else 16.sp, lineHeight = 20.sp)
                Text(if (compact && state?.mode == "auto" && !state.alarm) watch.label else label,
                    color = color, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    fontSize = if (compact) 11.sp else 13.sp, lineHeight = 18.sp, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun DoorWatchAlerts(watch: DoorWatch) {
    val message = watch.toast
    val alarm = watch.status?.takeIf { it.alarm }
    LaunchedEffect(message) {
        if (message != null) {
            delay(4_500L)
            watch.toast = null
        }
    }
    if (alarm == null && message == null) return
    Popup(alignment = Alignment.TopCenter) {
        Column(Modifier.statusBarsPadding().padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (alarm != null) Notice("[긴급] ${alarm.cameraLabel}", Color(0xFFB3182A), Color.White)
            if (message != null) Notice(message, Color(0xFFFFB62E), Color(0xFF281800))
        }
    }
}

@Composable
private fun Notice(text: String, background: Color, foreground: Color) {
    Surface(Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, shape = RoundedCornerShape(20.dp),
        shadowElevation = 8.dp, color = background, contentColor = foreground) {
        Text(text, Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
            fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(112.dp), color = Tokens.subdued, fontSize = 14.sp)
        Text(value, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
private fun DoorWatchDetails(watch: DoorWatch) {
    val state = watch.status
    Column(Modifier.fillMaxWidth().background(Tokens.cardAlt, RoundedCornerShape(16.dp)).padding(15.dp)) {
        StatusLine("서버", watch.client?.origin ?: "연결 안 됨")
        StatusLine("경계 모드", when (state?.mode) {
            "auto" -> "자동 · " + watch.label
            null -> watch.label
            else -> "수동 · " + watch.label
        })
        StatusLine("방문 카메라", state?.cameraLabel ?: "확인 대기")
        StatusLine("얼굴 등록", if (watch.registered) "완료" else "미등록")
        StatusLine("본인 확인", when {
            watch.enrolling -> "등록 중"
            !watch.registered -> "얼굴 등록 필요"
            !watch.permitted -> "권한 필요"
            state == null -> "서버 연결 대기"
            state.mode != "auto" -> "PC에서 얼굴 자동 선택"
            state.presence == true -> "본인 확인됨"
            state.presence == false -> "자리 비움"
            else -> "확인 중"
        })
    }
    watch.problem?.let { Text(it, Modifier.padding(top = 8.dp), color = Tokens.danger) }
}

@Composable
internal fun DoorWatchDialog(watch: DoorWatch, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var unlocked by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var requestEnrollment by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        watch.permitted = allowed
        watch.enrolling = allowed && requestEnrollment && unlocked
        requestEnrollment = false
        error = if (allowed) null else "얼굴 인식을 사용하려면 카메라 권한을 허용해 주세요."
    }
    DisposableEffect(watch) {
        onDispose {
            if (watch.enrolling) {
                watch.enrolling = false
                watch.resetSample()
            }
        }
    }
    LaunchedEffect(unlocked) {
        if (unlocked) {
            delay(120_000L)
            unlocked = false
            confirmDelete = false
            watch.enrolling = false
        }
    }
    fun perform(action: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = doorWatchError(e)
            } finally {
                busy = false
            }
        }
    }

    val paired = watch.client != null
    ConsoleDialog("DoorWatch", onDismiss = { if (!busy) dismiss() }, enabled = !busy, secure = true) {
        item { DoorWatchDetails(watch) }
        item {
            Text("얼굴 인식", Modifier.padding(top = 14.dp, bottom = 4.dp),
                fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text("자동 모드에서 이 앱을 화면에 띄우면 본인을 확인해요. 얼굴 특징은 이 기기에만 암호화해 저장하고 서버에는 등록 여부와 확인 결과만 보내요.",
                color = Tokens.subdued, fontSize = 14.sp, lineHeight = 21.sp)
            if ((watch.enrolling || watch.monitoring) && watch.feedback.isNotBlank()) {
                Text(watch.feedback, Modifier.padding(vertical = 12.dp), color = Tokens.accent,
                    fontWeight = FontWeight.Bold)
            }
        }
        if (paired && watch.registered && !watch.permitted) item {
            Button({ permission.launch(Manifest.permission.CAMERA) }) { Text("카메라 권한 요청") }
        }
        if (paired && !watch.permitted && error != null) item {
            TextButton({
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")))
            }) { Text("앱 권한 설정 열기") }
        }
        if (watch.ready && !unlocked) item {
            Text(if (!paired) "PC에서 발급한 연결 코드를 입력해 주세요."
                else "얼굴 등록·삭제와 연결 해제에는 기존 연결 코드가 필요해요.",
                Modifier.padding(top = 12.dp), fontSize = 14.sp)
            OutlinedTextField(input, { input = it.take(1025) },
                Modifier.fillMaxWidth().padding(vertical = 6.dp), singleLine = true,
                enabled = !busy, label = { Text("연결 코드") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation())
            Button({
                val code = input
                input = ""
                perform {
                    val client = watch.client
                    if (client == null) watch.pair(code)
                    else if (!client.matches(code)) throw DoorWatchRejected()
                    unlocked = true
                }
            }, enabled = !busy && input.isNotBlank()) {
                Text(if (busy) "확인 중" else if (paired) "관리 잠금 해제" else "연결")
            }
        }
        if (paired && unlocked) item {
            when {
                watch.enrolling -> OutlinedButton({
                    watch.enrolling = false
                    watch.resetSample()
                }) { Text("등록 취소") }
                watch.registered -> {
                    if (confirmDelete) Text("이 기기에 저장한 얼굴 정보를 삭제할까요?",
                        Modifier.padding(top = 12.dp), color = Tokens.danger)
                    TextButton({
                        if (!confirmDelete) confirmDelete = true
                        else perform {
                            watch.deleteFace()
                            confirmDelete = false
                        }
                    }, enabled = !busy) {
                        Text(if (confirmDelete) "삭제 확인" else "얼굴 정보 삭제", color = Tokens.danger)
                    }
                    if (confirmDelete) TextButton({ confirmDelete = false }) { Text("취소") }
                }
                else -> {
                    Button({
                        error = null
                        if (context.hasDoorWatchCamera()) {
                            watch.permitted = true
                            watch.enrolling = true
                        } else {
                            requestEnrollment = true
                            permission.launch(Manifest.permission.CAMERA)
                        }
                    }, enabled = !busy) { Text("얼굴 등록") }
                    TextButton({
                        perform {
                            watch.unpair()
                            unlocked = false
                        }
                    }, enabled = !busy) { Text("연결 해제") }
                }
            }
        }
        error?.let { message -> item { Text(message, color = Tokens.danger) } }
    }
}
