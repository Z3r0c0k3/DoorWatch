package dev.frontconsole.launcher

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class DoorTone(val background: Color, val foreground: Color, val border: BorderStroke? = null)

@Composable
private fun tone(code: DoorWatchCode?): DoorTone = when (code) {
    DoorWatchCode.GREEN -> DoorTone(Color(0xFF27D393), Color(0xFF092B21))
    DoorWatchCode.YELLOW -> DoorTone(Color(0xFFFFCF43), Color(0xFF2E2000))
    DoorWatchCode.RED -> DoorTone(Color(0xFFE33E52), Color.White)
    DoorWatchCode.BLACK -> DoorTone(Color(0xFF090C12), Color.White, BorderStroke(1.dp, Color.White))
    else -> DoorTone(Tokens.cardAlt, Tokens.text)
}

@Composable
internal fun DoorWatchCard() {
    val watch = LocalDoorWatch.current ?: return
    val state = watch.status
    val colors = tone(watch.code)
    val label = watch.code?.label ?: watch.label
    val detail = when {
        state == null -> watch.label
        state.code !in listOf(DoorWatchCode.GREEN, DoorWatchCode.IDLE) -> state.cameraLabel
        state.mode != "auto" -> "수동 선택"
        watch.enrolling -> "등록 중"
        !watch.registered -> "얼굴 등록 필요"
        !watch.permitted -> "권한 필요"
        watch.remainingSeconds != null -> if (watch.remainingSeconds == 0) "해제 확인 중" else "해제까지 ${watch.remainingSeconds}초"
        state.presence == true -> "자동 · 본인 확인"
        state.presence == false -> "자동 · 자리 비움"
        watch.feedback.startsWith("여러 얼굴") -> "여러 얼굴 · 유지"
        else -> "자동 · 판정 대기"
    }
    Surface(Modifier.fillMaxSize(), shape = Tokens.cardShape, color = colors.background,
        contentColor = colors.foreground, border = colors.border) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val compact = maxWidth < 154.dp
            val showDetail = !compact && maxHeight >= 68.dp
            val iconSize = if (maxWidth < 205.dp) 32.dp else 40.dp
            Row(Modifier.padding(horizontal = if (compact) 4.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!compact) {
                    Box(Modifier.size(iconSize).background(colors.foreground.copy(alpha = .12f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        Glyph(Symbol.SHIELD, colors.foreground)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Column(horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start) {
                    Text(if (!showDetail && state?.mode == "auto") detail else "DoorWatch",
                        fontWeight = FontWeight.SemiBold, maxLines = 1,
                        fontSize = if (compact) 11.sp else 13.sp, lineHeight = 16.sp)
                    Text(label, fontWeight = FontWeight.Bold, maxLines = 1,
                        fontSize = if (compact) 11.sp else 16.sp, lineHeight = 20.sp, overflow = TextOverflow.Ellipsis)
                    if (showDetail && state != null) {
                        Text(detail, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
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
    val shown = if (alarm != null) "Code Red · [긴급] ${alarm.cameraLabel}" else message ?: return
    val colors = tone(watch.code)
    Popup(alignment = Alignment.TopCenter) {
        Box(Modifier.statusBarsPadding().padding(14.dp)) {
            Notice(shown, colors)
        }
    }
}

@Composable
private fun Notice(text: String, colors: DoorTone) {
    Surface(Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, shape = RoundedCornerShape(20.dp),
        shadowElevation = 8.dp, color = colors.background, contentColor = colors.foreground, border = colors.border) {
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
    watch.code?.let { code ->
        val colors = tone(code)
        val detail = when (code) {
            DoorWatchCode.IDLE -> "감지 동작 중지"
            DoorWatchCode.GREEN -> "이상 없음"
            else -> state?.cameraLabel ?: "서버 연결 확인 필요"
        }
        Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(16.dp),
            color = colors.background, contentColor = colors.foreground, border = colors.border) {
            Text("${code.label} · $detail", Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
                fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
    }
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
            state.mode != "auto" -> "얼굴 자동 선택 필요"
            watch.remainingSeconds == 0 -> "해제 응답 확인 중"
            watch.remainingSeconds != null -> "미인식 · 해제까지 ${watch.remainingSeconds}초"
            state.presence == true -> "본인 확인됨"
            state.presence == false -> "자리 비움"
            else -> "판정 대기 · 경계 상태 유지"
        })
    }
    watch.problem?.let { Text(it, Modifier.padding(top = 8.dp), color = Tokens.danger) }
}

@Composable
private fun DoorWatchModes(watch: DoorWatch, busy: Boolean, select: (String) -> Unit) {
    Text("모든 기기의 경계 모드", Modifier.padding(top = 12.dp), fontWeight = FontWeight.Bold)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        val modes = listOf("armed" to "경계", "disarmed" to "해제", "auto" to "얼굴 자동")
        for ((mode, label) in modes) {
            val selected = mode == watch.status?.mode
            val colors = if (selected) tone(watch.code) else tone(null)
            Button({ select(mode) }, Modifier.weight(1f),
                enabled = watch.status != null && !selected && !busy && !watch.enrolling,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.background, contentColor = colors.foreground,
                    disabledContainerColor = if (selected) colors.background else Tokens.cardAlt,
                    disabledContentColor = if (selected) colors.foreground else Tokens.subdued),
                contentPadding = PaddingValues(horizontal = 3.dp, vertical = 8.dp),
                border = if (selected) colors.border ?: BorderStroke(2.dp, Tokens.text) else null) {
                Text(if (selected) "✓ $label" else label, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun DoorWatchDialog(watch: DoorWatch, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var input by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var checkedOrigin by remember { mutableStateOf("") }
    var checkedPin by remember { mutableStateOf("") }
    var legacy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var unlocked by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var requestEnrollment by remember { mutableStateOf(false) }
    var requestVerification by remember { mutableStateOf(false) }
    var lockGeneration by remember { mutableIntStateOf(0) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        watch.permitted = allowed
        watch.enrolling = allowed && requestEnrollment && unlocked
        requestEnrollment = false
        error = if (allowed) null else "얼굴 인식을 사용하려면 카메라 권한을 허용해 주세요."
    }
    fun stopVerification() {
        if (requestVerification || watch.verifying || watch.verificationPassed) watch.cancelVerification()
        requestVerification = false
    }
    fun lockManagement() {
        lockGeneration++
        input = ""
        unlocked = false
        confirmDelete = false
        requestEnrollment = false
        stopVerification()
        if (watch.enrolling) {
            watch.enrolling = false
            watch.resetSample()
        }
    }
    DisposableEffect(watch, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            // The system camera permission dialog can pause an enrollment.
            if (event == Lifecycle.Event.ON_STOP ||
                (event == Lifecycle.Event.ON_PAUSE && !requestEnrollment)) lockManagement()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            lockManagement()
        }
    }
    LaunchedEffect(requestVerification, watch.verificationPassed, watch.verifying) {
        if (!requestVerification) return@LaunchedEffect
        when {
            watch.verificationPassed -> {
                // Never use an automatic presence update to unlock management.
                unlocked = watch.registered && watch.permitted && watch.client != null &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                stopVerification()
            }
            !watch.verifying -> {
                stopVerification()
                error = "얼굴 확인을 마치지 못했어요. 다시 시도하거나 비밀번호로 잠금을 풀어 주세요."
            }
        }
    }
    LaunchedEffect(unlocked) {
        if (unlocked) {
            delay(120_000L)
            lockManagement()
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
        if (paired) item {
            DoorWatchModes(watch, busy) { mode -> perform { watch.setMode(mode) } }
        }
        item {
            Text("얼굴 인식", Modifier.padding(top = 14.dp, bottom = 4.dp),
                fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text("자동 모드에서 이 앱을 화면에 띄우면 본인을 확인해요. 얼굴 특징은 이 기기에만 암호화해 저장하고 서버에는 등록 여부와 확인 결과만 보내요.",
                color = Tokens.subdued, fontSize = 14.sp, lineHeight = 21.sp)
            if (!requestVerification && (watch.enrolling || watch.monitoring) && watch.feedback.isNotBlank()) {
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
            val previous = watch.client
            val needsPin = !legacy && previous == null && checkedPin.isEmpty()
            Text(if (!paired) "DoorWatch 서버에 연결" else "등록 정보 관리",
                Modifier.padding(top = 12.dp), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (requestVerification) {
                Text(watch.verificationPrompt, Modifier.padding(top = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                    color = Tokens.accent, fontWeight = FontWeight.Bold)
                if (watch.feedback.isNotBlank()) {
                    Text(watch.feedback, Modifier.padding(top = 6.dp), color = Tokens.subdued, fontSize = 14.sp)
                }
                OutlinedButton({ stopVerification() }, Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text("얼굴 확인 취소")
                }
                return@item
            }
            if (paired && watch.registered && watch.permitted) {
                Button({
                    input = ""
                    error = null
                    requestVerification = true
                    watch.startVerification()
                }, Modifier.fillMaxWidth().padding(vertical = 6.dp), enabled = !busy) {
                    Text("얼굴로 관리 잠금 해제")
                }
                Text("12초 안에 안내에 따라 고개를 움직여 주세요. 이 기기에서만 확인해요.",
                    color = Tokens.subdued, fontSize = 14.sp, lineHeight = 21.sp)
            }
            if (!legacy && previous == null) {
                OutlinedTextField(address, {
                    address = it.take(160)
                    checkedOrigin = ""
                    checkedPin = ""
                }, Modifier.fillMaxWidth().padding(vertical = 6.dp), singleLine = true,
                    enabled = !busy, label = { Text("서버 주소 또는 내부 IP") })
                if (checkedPin.isNotEmpty()) {
                    Text("서버에 표시된 SHA-256 지문과 일치할 때만 로그인하세요.\n$checkedPin",
                        color = Tokens.subdued, fontSize = 14.sp)
                }
            }
            if (!needsPin) {
                OutlinedTextField(input, { input = it.take(if (legacy) 1025 else 128) },
                    Modifier.fillMaxWidth().padding(vertical = 6.dp), singleLine = true,
                    enabled = !busy, label = { Text(if (legacy) "기존 연결 코드" else "공통 비밀번호") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation())
            }
            Button({
                val value = input
                val submittedAt = lockGeneration
                input = ""
                perform {
                    if (needsPin) {
                        val origin = runCatching { DoorWatchLogin.origin(address) }.getOrElse {
                            throw DoorWatchLoginError("서버의 사설 IPv4 주소를 입력하세요.")
                        }
                        checkedPin = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            DoorWatchLogin.inspect(origin)
                        }
                        checkedOrigin = origin
                    } else {
                        if (legacy) {
                            if (previous == null) watch.pair(value)
                            else if (!previous.matches(value)) throw DoorWatchRejected()
                        } else {
                            val code = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                DoorWatchLogin.exchange(previous?.origin ?: checkedOrigin,
                                    previous?.certificatePin ?: checkedPin, value, previous)
                            }
                            watch.pair(code)
                        }
                        // A sign-in started before leaving the app may still finish in the background.
                        unlocked = submittedAt == lockGeneration &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    }
                }
            }, enabled = !busy && (if (needsPin) address.isNotBlank() else input.isNotBlank())) {
                Text(when {
                    busy -> "확인 중"
                    needsPin -> "서버 확인"
                    paired -> "관리 잠금 해제"
                    legacy -> "연결"
                    else -> "지문 확인 후 로그인"
                })
            }
            TextButton({ legacy = !legacy; input = ""; error = null }, enabled = !busy) {
                Text(if (legacy) "공통 비밀번호 사용" else "기존 연결 코드 사용")
            }
        }
        if (paired && unlocked) item {
            Text("관리 잠금이 풀렸어요. 2분이 지나거나 창을 닫으면 다시 잠겨요.",
                Modifier.padding(top = 12.dp), color = Tokens.subdued, fontSize = 14.sp, lineHeight = 21.sp)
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
