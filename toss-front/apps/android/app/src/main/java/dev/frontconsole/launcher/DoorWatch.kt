package dev.frontconsole.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val LocalDoorWatch = staticCompositionLocalOf<DoorWatch?> { null }

internal fun Context.hasDoorWatchCamera() =
    checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

internal class DoorWatch(private val context: Context) {
    private val secret = DeviceSecret(context, "doorwatch-connection", "front.doorwatch.connection")
    var client by mutableStateOf<DoorWatchClient?>(null)
        private set
    var status by mutableStateOf<DoorWatchStatus?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var registered by mutableStateOf(false)
        private set
    var enrolling by mutableStateOf(false)
    var permitted by mutableStateOf(false)
    var feedback by mutableStateOf("")
        private set
    var toast by mutableStateOf<String?>(null)
    private var match: Boolean? = null
    private var sampledAt = 0L
    // A poll started before the user taps a mode must not overwrite its response.
    private val requests = Mutex()

    val code get() = if (problem != null) DoorWatchCode.BLACK else status?.code
    val label get() = when {
        !ready -> "준비 중"
        problem != null -> "연결 오류"
        client == null -> "연결하기"
        else -> status?.modeLabel ?: "연결 중"
    }
    val monitoring get() = registered && permitted && status?.mode == "auto" && !enrolling

    suspend fun load() {
        try {
            registered = withContext(Dispatchers.IO) { DoorWatchFaceStore.registered(context) }
            client = withContext(Dispatchers.IO) { secret.read()?.let(DoorWatchClient::parse) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = "기기에 저장된 연결 정보를 읽을 수 없어요."
        }
        ready = true
    }

    suspend fun pair(code: String) {
        val candidate = DoorWatchClient.parse(code)
        val first = withContext(Dispatchers.IO) {
            val state = candidate.poll(null, registered)
            secret.save(code.trim())
            state
        }
        problem = null
        status = first
        client = candidate
    }

    suspend fun unpair() {
        check(!registered)
        withContext(Dispatchers.IO) { secret.clear() }
        client = null
        disconnected()
    }

    suspend fun deleteFace() {
        check(!enrolling)
        check(withContext(Dispatchers.IO) { DoorWatchFaceStore.delete(context) })
        registered = false
        resetSample()
    }

    fun enrolled() {
        enrolling = false
        registered = true
        resetSample()
    }

    fun sample(present: Boolean?, message: String) {
        match = present.takeIf { monitoring }
        sampledAt = SystemClock.elapsedRealtime()
        feedback = message
    }

    fun resetSample() {
        match = null
        feedback = ""
    }

    fun disconnected(message: String? = null) {
        if (message == null) toast = null
        else if (problem == null) toast = "Code Black · 서버 연결 확인 필요"
        status = null
        problem = message
        resetSample()
    }

    suspend fun report(active: DoorWatchClient) = requests.withLock {
        if (active !== client) return@withLock
        val now = SystemClock.elapsedRealtime()
        val present = match.takeIf { monitoring && now - sampledAt <= 2_000L }
        val enrolled = registered
        val next = withContext(Dispatchers.IO) { active.poll(present, enrolled) }
        if (active === client) accept(next)
    }

    suspend fun setMode(mode: String) = requests.withLock {
        val active = checkNotNull(client)
        val next = withContext(Dispatchers.IO) { active.setMode(mode) }
        if (active === client) accept(next)
    }

    private fun accept(next: DoorWatchStatus) {
        val message = next.notice(status, code)
        if (message != null || next.code != code || status?.modeEvent != next.modeEvent) toast = message
        if (next.mode != "auto" && !enrolling) resetSample()
        status = next
        problem = null
    }
}

// Attached to the launcher, independent of which tab is visible. A lost
// connection, revoked permission or stale camera frame is unknown, never "away".
@Composable
internal fun rememberDoorWatch(): DoorWatch {
    val context = LocalContext.current.applicationContext
    val watch = remember(context) { DoorWatch(context) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(watch) { watch.load() }
    LaunchedEffect(foreground) {
        watch.permitted = foreground && context.hasDoorWatchCamera()
        if (!foreground) watch.resetSample()
    }
    val client = watch.client
    LaunchedEffect(client, foreground) {
        if (client == null) return@LaunchedEffect
        if (!foreground) {
            watch.disconnected()
            return@LaunchedEffect
        }
        while (isActive) {
            try {
                watch.report(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (client !== watch.client) break
                watch.disconnected(doorWatchError(e))
            }
            delay(if (watch.problem == null) 900L else 3_000L)
        }
    }
    DoorWatchFaceCapture(
        enabled = foreground && watch.permitted && (watch.enrolling || watch.monitoring),
        enrolling = watch.enrolling,
        onSample = watch::sample,
        onEnrolled = watch::enrolled
    )
    return watch
}
