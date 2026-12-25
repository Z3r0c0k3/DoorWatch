package dev.frontconsole.launcher

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Shared lifecycle for the two OPNsense configuration grids. Refresh errors
// must not hide a pending apply, and polling must stop before a write.
internal class OpnGrid<T>(private val scope: CoroutineScope, val scroll: LazyListState) {
    var data by mutableStateOf<T?>(null)
    var loadError by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var saving by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
    var saveError by mutableStateOf<String?>(null)
    var pending by mutableStateOf<String?>(null)
    val editable get() = data != null && loadError == null && !saving && pending == null

    fun submit(success: String, applyOnly: Boolean = false, change: suspend () -> OpnCommit) {
        if (saving || (applyOnly && pending == null) || (!applyOnly && !editable)) return
        saving = true
        notice = null
        saveError = null
        scope.launch { scroll.scrollToItem(0) }
        scope.launch {
            try {
                pending = change().applyError
                if (pending == null) notice = success
            } catch (error: Exception) {
                saveError = error.labMessage()
            } finally {
                saving = false
                revision++
            }
        }
    }
}

@Composable
internal fun <T> rememberOpnGrid(api: LabApi, privilege: String, period: Long = 0L,
                                fetch: suspend () -> T): OpnGrid<T> {
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    val state = remember(api) { OpnGrid<T>(scope, scroll) }
    val foreground = labForeground()
    val read by rememberUpdatedState(fetch)
    LabBusy(state.saving)
    LaunchedEffect(state, state.revision, state.saving, foreground) {
        if (!foreground || state.saving) return@LaunchedEffect
        do {
            state.loading = true
            try {
                state.data = read()
                state.loadError = null
            } catch (error: Exception) {
                state.loadError = error.opnReadMessage(privilege)
                // Do not repeatedly submit bad credentials or hammer an unsupported endpoint.
                if (error is LabException && error.status in 400..499) break
            } finally {
                state.loading = false
            }
            if (period == 0L) break
            delay(period)
        } while (true)
    }
    return state
}

@Composable
internal fun OpnGridStatus(state: OpnGrid<*>, api: LabApi, applyPath: String, warning: String) {
    var retry by remember(state) { mutableStateOf(false) }
    if (state.saving) LabHint("변경 사항을 처리하고 있어요.")
    if (state.data == null && state.loading) LabHint("목록을 불러오고 있어요.")
    state.loadError?.let {
        LabError(if (state.data == null) it else "마지막으로 받은 목록이에요. $it")
    }
    state.notice?.let { LabHint(it) }
    state.saveError?.let { LabError(it) }
    state.pending?.let {
        LabError(it)
        LabButton("저장된 설정 다시 적용", enabled = !state.saving) { retry = true }
    }
    if (retry) ConsoleDialog("저장한 설정을 적용할까요?", { retry = false }, "다시 적용",
        enabled = !state.saving, onConfirm = {
            retry = false
            state.submit("저장한 설정을 적용했어요.", applyOnly = true) { opnApply(api, applyPath) }
        }) {
        item { LabHint(warning) }
    }
}

@Composable
internal fun OpnWebButton(label: String, url: String, enabled: Boolean) {
    val context = LocalContext.current
    LabButton(label, enabled = enabled) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(context, "브라우저를 열 수 없어요.", Toast.LENGTH_SHORT).show() }
    }
}

private const val NAT_WARNING = "방화벽을 다시 불러오면 OPNsense에 저장된 다른 변경 사항도 함께 적용될 수 있어요."

@Composable
internal fun OpnNatPanel(api: LabApi) {
    val grid = rememberOpnGrid(api, "Firewall: NAT: Destination NAT") { opnNatRules(api) }
    var dialog by remember(api) { mutableStateOf<OpnNatChange?>(null) }
    LazyColumn(Modifier.fillMaxSize(), state = grid.scroll, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            LabCard {
                LabTitle("포트 포워딩 · Destination NAT")
                grid.data?.let { LabHint("규칙 ${it.size}개 · 활성 ${it.count { rule -> rule.enabled }}개") }
                OpnGridStatus(grid, api, OP_NAT_APPLY, NAT_WARNING)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabButton("새로고침", Modifier.weight(1f), !grid.loading && !grid.saving) { grid.revision++ }
                    LabButton("규칙 추가", Modifier.weight(1f), grid.editable, primary = true) {
                        dialog = OpnNatChange(OpnNatEdit.ADD, form = OpnNatForm())
                    }
                }
                OpnWebButton("OPNsense에서 관리", api.origin + "/ui/firewall/d_nat", !grid.saving)
                if (grid.loadError != null) {
                    LabHint("Destination NAT API는 OPNsense 26.1 이상에서 지원해요.")
                    OpnWebButton("이전 버전 포트 포워딩", api.origin + "/firewall_nat.php", !grid.saving)
                }
            }
        }
        items(grid.data.orEmpty()) { rule ->
            LabCard {
                LabTitle(rule.name.ifEmpty { "이름 없는 규칙" })
                LabHint(rule.summary)
                LabMetric("상태", if (rule.enabled) "활성" else "비활성")
                LabMetric("출발지", rule.from)
                LabMetric("방화벽", rule.filterLabel)
                if (rule.mutable) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val action = if (rule.enabled) OpnNatEdit.DISABLE else OpnNatEdit.ENABLE
                        LabButton(action.label, Modifier.weight(1f), grid.editable) {
                            dialog = OpnNatChange(action, rule)
                        }
                        rule.simpleForm()?.let { form ->
                            LabButton("수정", Modifier.weight(1f), grid.editable) {
                                dialog = OpnNatChange(OpnNatEdit.UPDATE, rule, form)
                            }
                        }
                        LabButton("삭제", Modifier.weight(1f), grid.editable, danger = true) {
                            dialog = OpnNatChange(OpnNatEdit.DELETE, rule)
                        }
                    }
                } else LabHint("자동 생성 규칙 및 포워딩 제외 규칙은 읽기 전용이에요.")
            }
        }
    }
    dialog?.let { change ->
        OpnNatDialog(change, enabled = grid.editable, dismiss = { dialog = null }) { confirmed ->
            dialog = null
            grid.submit("규칙 ${confirmed.action.label} 작업을 완료했어요.") { confirmed.commit(api) }
        }
    }
}

@Composable
private fun OpnNatDialog(change: OpnNatChange, enabled: Boolean, dismiss: () -> Unit,
                         submit: (OpnNatChange) -> Unit) {
    val title = "포트 포워딩 ${change.action.label}"
    var draft by remember(change) { mutableStateOf(change.form) }
    var review by remember(change) { mutableStateOf(change.form == null) }
    val form = draft
    if (!review && form != null) {
        val error = form.error()
        ConsoleDialog(title, dismiss, "내용 확인", enabled && error == null, { review = true }) {
            item { LabHint("WAN 주소로 들어오는 IPv4 연결을 내부 장치로 전달해요.") }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (protocol in listOf("tcp", "udp")) {
                        LabButton(protocol.uppercase(), Modifier.weight(1f), primary = protocol == form.protocol) {
                            draft = form.copy(protocol = protocol)
                        }
                    }
                }
            }
            item { LabField(form.name, { draft = form.copy(name = it) }, "설명 (선택)") }
            item { LabField(form.external, { draft = form.copy(external = it.trim()) }, "WAN 포트", number = true) }
            item { LabField(form.target, { draft = form.copy(target = it.trim()) }, "내부 IPv4 주소") }
            item { LabField(form.internalPort, { draft = form.copy(internalPort = it.trim()) }, "내부 포트", number = true) }
            item { LabField(form.source, { draft = form.copy(source = it.trim()) }, "출발지 IPv4 (비우면 전체)") }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(form.registerRule, { draft = form.copy(registerRule = it) })
                    LabHint("이 포워딩에 대한 방화벽 허용 규칙 함께 등록")
                }
            }
            if (error != null) item { LabHint(error) }
        }
        return
    }
    ConsoleDialog("$title 확인", dismiss, "${change.action.label} 및 적용", enabled, {
        submit(change.copy(form = form))
    }) {
        change.original?.let { old ->
            item { LabTitle(old.name.ifBlank { "기존 규칙" }) }
            item { LabHint(old.summary) }
            item { LabMetric("출발지", old.from) }
            item { LabHint(old.filterLabel) }
        }
        if (form != null) {
            item { LabTitle(form.name.ifBlank { "설정할 규칙" }) }
            item { LabHint(form.summary) }
            item { LabMetric("출발지", form.source.ifEmpty { "모든 주소" }) }
            item {
                when {
                    form.registerRule && form.source.isEmpty() -> LabError("모든 출발지를 대상으로 방화벽 허용 규칙을 등록해요. 인터넷에서 접근할 수 있어요.")
                    form.registerRule -> LabHint("지정한 출발지의 연결을 허용하는 방화벽 규칙을 등록해요.")
                    else -> LabHint("방화벽 허용 규칙은 OPNsense에서 따로 관리해 주세요.")
                }
                if (change.original?.enabled == false) LabHint("비활성 상태는 유지돼요.")
            }
            item { LabButton("다시 수정") { review = false } }
        }
        if (change.action == OpnNatEdit.DELETE) item { LabError("삭제한 규칙은 복구할 수 없어요.") }
        if (change.action == OpnNatEdit.ENABLE) item { LabHint("방화벽 설정에 따라 외부에서 내부 장치에 접근할 수 있어요.") }
        item { LabHint(NAT_WARNING) }
    }
}
