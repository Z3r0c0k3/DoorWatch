package dev.frontconsole.launcher

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LabSetup(service: LabService, vault: LabVault, saved: LabProfile?, unreadable: Boolean,
                      done: (LabProfile?) -> Unit) {
    val context = LocalContext.current
    val pve = service == LabService.PVE
    val scope = rememberCoroutineScope()
    // Keep unsaved credentials out of Android's saved instance state.
    var address by remember { mutableStateOf(saved?.origin.orEmpty()) }
    var pin by remember { mutableStateOf(saved?.pin.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var success by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    LabBusy(working)
    fun changed() {
        error = null
        success = null
    }
    fun submit(save: Boolean) {
        if (working) return
        working = true
        changed()
        scope.launch {
            try {
                val profile = labDraft(service, address, key, secret, pin, saved)
                if (save) {
                    withContext(Dispatchers.IO) { vault.save(profile) }
                    Toast.makeText(context, "연결 설정을 저장했어요.", Toast.LENGTH_SHORT).show()
                    done(profile)
                } else {
                    val summary = labCheck(service, LabHttp(profile))
                    success = "연결 성공 · $summary"
                }
            } catch (e: Exception) {
                error = if (save && e !is LabException) "기기에 설정을 저장하지 못했어요." else e.labMessage()
            } finally { working = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !pve && !working) {
            working = true
            changed()
            scope.launch {
                try {
                    val credentials = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { labBytes(it, 8192) }
                            ?: throw LabException("키 파일을 열 수 없어요.")
                        opnKeyFile(bytes.toString(Charsets.UTF_8))
                    }
                    key = credentials.first
                    secret = credentials.second
                    success = "키 파일을 읽었어요. 서버 주소를 확인하고 연결을 테스트하세요."
                } catch (e: Exception) {
                    error = if (e is LabException) e.labMessage() else "키 파일을 읽지 못했어요."
                } finally { working = false }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            LabCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pictogram(if (pve) "sync" else "homelab", Modifier.size(44.dp))
                    Column(Modifier.padding(start = 12.dp)) {
                        LabTitle(service.label)
                        LabHint(if (pve) "VM · CT 관리용 API 토큰" else "네트워크 관리용 API 키")
                    }
                }
                if (unreadable) LabError("저장한 인증 정보를 열지 못했어요. 새로 입력하거나 이 연결을 삭제해 주세요.")
                LabTextInput(address, { address = it; changed() }, "서버 주소 또는 IP",
                    type = KeyboardType.Uri, enabled = !working)
                LabHint("HTTPS · 기본 포트 ${service.defaultPort}. 다른 포트는 주소 뒤에 :포트번호를 붙이세요.")
                val keep = if (saved == null) "" else " · 비워 두면 기존 값 유지"
                LabTextInput(key, { key = it; changed() }, (if (pve) "토큰 ID" else "API 키") + keep,
                    type = if (pve) KeyboardType.Ascii else KeyboardType.Password, enabled = !working)
                LabTextInput(secret, { secret = it; changed() }, (if (pve) "토큰 시크릿" else "API 시크릿") + keep,
                    type = KeyboardType.Password, enabled = !working)
                if (!pve) LabButton("키 파일 불러오기", Modifier.fillMaxWidth(), !working) {
                    runCatching { picker.launch(arrayOf("*/*")) }
                        .onFailure { error = "파일 선택 앱을 열 수 없어요. 키와 시크릿을 직접 입력하세요." }
                }
                LabHint(if (pve) "데이터센터 → 권한 → API 토큰에서 발급하세요. ID 형식은 사용자@영역!토큰이름이에요."
                    else "시스템 → 액세스 → 사용자에서 발급한 API 키 파일을 사용할 수 있어요.")
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Tokens.line)
                LabTextInput(pin, { pin = it; changed() }, "인증서 SHA-256 지문 (선택)",
                    type = KeyboardType.Ascii, enabled = !working)
                LabHint("공인 인증서라면 비워 두세요. 자체 서명 인증서라면 서버에서 직접 확인한 인증서 지문 64자리를 입력하세요.")
                error?.let { LabError(it) }
                success?.let { Text(it, color = Tokens.success, fontSize = 14.sp, lineHeight = 21.sp) }
                Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    LabButton("연결 테스트", Modifier.weight(1f), !working) { submit(false) }
                    LabButton("저장", Modifier.weight(1f), !working, primary = true) { submit(true) }
                }
            }
        }
        item {
            LabCard {
                Text("인증 정보 보관", fontSize = 16.sp, color = Tokens.text, fontWeight = FontWeight.Bold)
                LabHint("프론트2에 암호화해 저장하며 PC로 동기화하지 않아요. 필요한 권한만 부여한 전용 계정을 사용하세요.")
                if (saved != null || unreadable) {
                    LabButton("이 연결 삭제", Modifier.fillMaxWidth(), !working, danger = true) { removing = true }
                }
            }
        }
    }
    if (removing) ConsoleDialog("연결을 삭제할까요?", { removing = false }, "삭제", !working, onConfirm = {
        removing = false
        working = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { vault.remove(service) }
                done(null)
            } catch (_: Exception) { error = "저장된 설정을 지우지 못했어요." }
            finally { working = false }
        }
    }) {
        item { LabHint("프론트2에 저장한 ${service.label}의 주소와 인증 정보를 삭제해요. 서버의 계정과 API 키는 유지됩니다.") }
    }
}
