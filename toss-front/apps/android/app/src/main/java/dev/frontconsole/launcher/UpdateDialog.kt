package dev.frontconsole.launcher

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun UpdateButton(updates: AppUpdates) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(updates, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                updates.checkIfDue()
                delay(6 * 60 * 60_000L)
            }
        }
    }
    val state by updates.state.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    var show by rememberSaveable { mutableStateOf(false) }
    IconButton({ show = true }) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            Glyph(Symbol.UPDATE, Tokens.subdued, Modifier.size(21.dp), "앱 업데이트")
            if (state.offer != null) Box(Modifier.align(Alignment.TopEnd).size(8.dp).background(Tokens.primary, CircleShape))
        }
    }
    if (show) UpdateDialog(state, updates) { show = false }
}

@Composable
private fun UpdateDialog(state: UpdateState, updates: AppUpdates, dismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val offer = state.offer
    // No rememberSaveable, clipboard reads or saved-instance-state persistence for credentials.
    var token by remember { mutableStateOf("") }
    var requested by rememberSaveable { mutableStateOf(false) }
    fun allowed() = context.packageManager.canRequestPackageInstalls()
    fun startInstallation() {
        requested = true
        if (state.installer == null) updates.download()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (allowed()) startInstallation()
        else updates.installationError("설치를 계속하려면 Front PORTAL의 ‘이 출처 허용’을 켜 주세요.")
    }
    LaunchedEffect(state.installer, requested) {
        val file = state.installer ?: return@LaunchedEffect
        if (!requested) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            requested = false
            runCatching { context.startActivity(updates.installIntent(file)) }
                .onFailure { updates.installationError("설치 화면을 열지 못했어요. 설치 권한을 확인해 주세요.") }
        }
    }
    val action = when {
        state.progress != null -> "받는 중 ${state.progress}%"
        state.busy -> "확인 중"
        !state.configured -> "확인 후 저장"
        state.installer != null -> "설치 계속"
        offer != null -> "지금 업데이트"
        else -> "업데이트 확인"
    }
    ConsoleDialog("앱 업데이트", dismiss, action, !state.busy && (state.configured || token.isNotBlank()),
        onConfirm = {
            when {
                !state.configured -> {
                    updates.check(token)
                    token = ""
                }
                offer == null -> updates.check()
                allowed() -> startInstallation()
                else -> runCatching {
                    permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")))
                }.onFailure { updates.installationError("설정에서 Front PORTAL의 ‘알 수 없는 앱 설치’를 허용해 주세요.") }
            }
        }, secure = !state.configured) {
        item {
            Column(Modifier.fillMaxWidth().background(Tokens.tint, RoundedCornerShape(18.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val build = BuildConfig.RELEASE_BUILD.takeIf { it > 0 }?.let { " · 빌드 $it" }.orEmpty()
                Text("Front PORTAL  ${BuildConfig.VERSION_NAME}$build", color = Tokens.accent,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(when {
                    offer != null -> "새 버전 ${offer.version} · 빌드 ${offer.build}"
                    state.busy -> "릴리스를 확인하고 있어요"
                    state.checked -> "최신 버전이에요"
                    !state.configured -> "GitHub에 연결해 주세요"
                    else -> "업데이트를 확인해 주세요"
                }, color = Tokens.text, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                if (offer != null) Text("Android · 약 ${(offer.size + 1_048_575) / 1_048_576} MB",
                    color = Tokens.subdued, fontSize = 14.sp)
                if (state.progress != null) LinearProgressIndicator(progress = { state.progress / 100f },
                    modifier = Modifier.fillMaxWidth(), color = Tokens.primary)
                else if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Tokens.primary)
            }
        }
        if (state.error != null) item {
            Text(state.error, Modifier.padding(top = 8.dp), color = Tokens.danger, fontSize = 15.sp, lineHeight = 22.sp)
        }
        if (!state.configured) {
            item {
                Text("비공개 저장소 $PORTAL_REPO 하나에만 Contents 읽기 권한을 준 GitHub 세부 액세스 토큰을 입력하세요.",
                    Modifier.padding(vertical = 8.dp), color = Tokens.subdued, fontSize = 15.sp, lineHeight = 22.sp)
                OutlinedTextField(value = token, onValueChange = { if (it.length <= 255) token = it },
                    enabled = !state.busy, singleLine = true, label = { Text("GitHub 토큰") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
                Text("토큰은 이 기기에만 암호화해 저장해요. 공유 클립보드로 전송하지 마세요.",
                    Modifier.padding(top = 8.dp), color = Tokens.subdued, fontSize = 13.sp, lineHeight = 19.sp)
            }
        } else {
            item {
                Text(if (offer == null) "앱이 열려 있을 때 6시간마다 새 버전을 확인해요. 업데이트가 있으면 상단 아이콘에 파란 점이 표시돼요."
                    else "설치 허용 화면이 열리면 ‘이 출처 허용’을 켜고 돌아오세요. Android에서 설치를 확인하면 앱이 다시 시작돼요. 허브를 사용 중이면 업데이트 후 다시 켜 주세요.",
                    Modifier.padding(top = 8.dp), color = Tokens.subdued, fontSize = 15.sp, lineHeight = 22.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (offer != null) TextButton({ updates.check() }, enabled = !state.busy) {
                        Text("다시 확인", color = Tokens.accent)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(updates::clear, enabled = !state.busy) { Text("토큰 지우기", color = Tokens.subdued) }
                }
            }
        }
    }
}
