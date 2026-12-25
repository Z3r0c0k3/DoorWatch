package dev.frontconsole.launcher

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal val LocalSchedule = compositionLocalOf<ScheduleModel?> { null }

internal sealed interface SchedulePrompt {
    data object Account : SchedulePrompt
    data object Permission : SchedulePrompt
    data class Consent(val intent: PendingIntent) : SchedulePrompt
}

internal class ScheduleModel(private val app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val cache = AtomicFile(File(app.noBackupFilesDir, "schedule-v1.json"))
    private var zone = ZoneId.systemDefault()
    private var today = LocalDate.now(zone)
    private var lastTry = 0L
    val prompts = Channel<SchedulePrompt>(Channel.BUFFERED)
    var accounts by mutableStateOf(emptyList<AccountSchedule>())
        private set
    var device by mutableStateOf<AccountSchedule?>(null)
        private set
    var busy by mutableStateOf(true)
        private set
    var notice by mutableStateOf<String?>(null)
    var date by mutableStateOf(today)
        private set
    val feeds get() = device?.let { listOf(it) } ?: accounts
    val events by derivedStateOf { feeds.flatMap { it.visibleEvents() }.sortedBy { it.start } }
    val tasks by derivedStateOf { accounts.flatMap { it.tasks }.sortedBy { it.due ?: LocalDate.MAX } }
    val connected get() = feeds.isNotEmpty()
    val hasError get() = feeds.any { it.error != null || it.tasksError != null }
    fun select(day: LocalDate) { date = day }
    fun selectNext() {
        date = upcoming(events, Instant.now())?.start?.atZone(zone)?.toLocalDate()?.coerceAtLeast(today) ?: today
    }

    init {
        viewModelScope.launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    if (cache.baseFile.exists()) JSONObject(cache.readFully().toString(Charsets.UTF_8)) else null
                }
                if (json != null) {
                    accounts = withContext(Dispatchers.Default) { decodeSchedule(json.toString(), zone) }
                    val hidden = json.optJSONArray("device")
                    if (accounts.isEmpty() && hidden != null && calendarGranted()) {
                        device = AccountSchedule("기기 캘린더",
                            hidden = List(hidden.length()) { hidden.getString(it) }.toSet())
                    }
                }
            } catch (_: Exception) {
                notice = "저장된 일정을 열 수 없어요. 다시 연결해 주세요."
            } finally {
                busy = false
            }
            refresh()
        }
    }

    private suspend fun persist() {
        val profiles = accounts
        val hidden = device?.hidden
        val currentZone = zone
        withContext(Dispatchers.IO) {
            val json = JSONObject(encodeSchedule(profiles, currentZone))
            if (hidden != null) json.put("device", JSONArray(hidden.toList()))
            val stream = cache.startWrite()
            try {
                stream.write(json.toString().toByteArray())
                cache.finishWrite(stream)
            } catch (e: Exception) {
                cache.failWrite(stream)
                throw e
            }
        }
    }

    private fun update(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = syncMessage(e)
            } finally {
                busy = false
            }
        }
    }

    private fun calendarGranted() =
        app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun tick() {
        if (busy) return
        val localZone = ZoneId.systemDefault()
        val current = LocalDate.now(localZone)
        if (localZone != zone || current != today) {
            if (zone != localZone) {
                accounts = accounts.map { it.copy(events = emptyList(), updated = 0) }
                device = device?.copy(events = emptyList(), updated = 0)
            }
            zone = localZone
            today = current
            date = current
            lastTry = 0L
        }
        if (device != null && !calendarGranted()) {
            remove(null)
            return
        }
        if (connected && System.currentTimeMillis() - lastTry !in 0L until 900_000L) refresh()
    }

    fun startGoogle(name: String? = null) {
        if (busy) return
        if (name == null && accounts.size >= 2) return
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) != ConnectionResult.SUCCESS) {
            notice = "이 기기에서 Google Play 서비스를 사용할 수 없어요. 기기 캘린더를 이용해 주세요."
            return
        }
        if (name == null) prompts.trySend(SchedulePrompt.Account)
        else update {
            val result = withContext(Dispatchers.IO) { authorize(app, name) }
            if (result.hasResolution()) {
                saved["account"] = name
                prompts.send(SchedulePrompt.Consent(requireNotNull(result.pendingIntent)))
            } else connect(name, result)
        }
    }

    fun consent(data: Intent?) {
        val name = saved.remove<String>("account") ?: return
        if (data == null) {
            notice = "Google 연결을 취소했어요."
            return
        }
        update {
            connect(name, Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data))
        }
    }

    private suspend fun connect(name: String, result: AuthorizationResult) {
        require(!result.accessToken.isNullOrBlank())
        if (accounts.none { it.name == name }) {
            if (accounts.size >= 2) return
            accounts = accounts + AccountSchedule(name)
        }
        device = null
        readAll(name, result)
    }

    fun startDevice() {
        if (busy || accounts.isNotEmpty()) return
        if (calendarGranted()) deviceResult(true) else prompts.trySend(SchedulePrompt.Permission)
    }

    fun deviceResult(granted: Boolean) {
        if (!granted) {
            notice = "기기 일정을 보려면 설정에서 캘린더 읽기를 허용해 주세요."
        } else if (accounts.isEmpty()) update {
            device = AccountSchedule("기기 캘린더")
            readAll()
        }
    }

    fun remove(name: String?) = update {
        if (name == null) device = null else accounts = accounts.filterNot { it.name == name }
        persist()
    }

    fun setCalendar(name: String?, id: String?, enabled: Boolean) = update {
        fun toggle(feed: AccountSchedule) = feed.copy(
            hidden = when {
                id == null -> if (enabled) emptySet() else feed.calendars.map { it.id }.toSet()
                enabled -> feed.hidden - id
                else -> feed.hidden + id
            })
        if (name == null) device = device?.let(::toggle) else {
            accounts = accounts.map { if (it.name == name) toggle(it) else it }
        }
        if (enabled && name != null) readAll(name) else persist()
    }

    fun refresh() { if (connected) update { readAll() } }

    private suspend fun readAll(name: String? = null, auth: AuthorizationResult? = null) {
        lastTry = System.currentTimeMillis()
        val local = device
        if (local != null) {
            val (start, end) = calendarRange(today)
            device = try {
                val (calendars, events) = withContext(Dispatchers.IO) {
                    deviceCalendarEvents(app, start, end, zone)
                }
                local.copy(calendars = calendars, events = events, updated = lastTry, error = null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                local.copy(events = emptyList(), error = "기기 캘린더와 읽기 권한을 확인해 주세요.")
            }
        } else {
            val previous = accounts
            accounts = withContext(Dispatchers.IO) {
                previous.map { old -> async {
                    if (name != null && name != old.name) old
                    else try {
                        googleSchedule(app, old, auth, zone)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val message = syncMessage(e)
                        old.copy(error = message, tasksError = message)
                    }
                } }.awaitAll()
            }
        }
        persist()
    }
}

@Composable
internal fun rememberSchedule(): ScheduleModel {
    val model = viewModel<ScheduleModel>()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val account = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val name = it.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (it.resultCode == Activity.RESULT_OK && !name.isNullOrBlank()) model.startGoogle(name)
        else model.notice = "계정 선택을 취소했어요."
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        model.consent(result.data?.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), model::deviceResult)
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                model.tick()
                delay(60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
    }
    LaunchedEffect(model) {
        for (prompt in model.prompts) {
            try {
                when (prompt) {
                    SchedulePrompt.Account -> account.launch(AccountManager.newChooseAccountIntent(
                        null, null, arrayOf("com.google"), null, null, null, null))
                    is SchedulePrompt.Consent -> consent.launch(IntentSenderRequest.Builder(prompt.intent).build())
                    SchedulePrompt.Permission -> permission.launch(Manifest.permission.READ_CALENDAR)
                }
            } catch (_: Exception) {
                model.notice = "계정 또는 권한 설정 화면을 열지 못했어요."
            }
        }
    }
    return model
}
