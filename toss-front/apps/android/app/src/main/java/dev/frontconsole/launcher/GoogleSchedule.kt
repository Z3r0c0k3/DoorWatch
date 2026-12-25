package dev.frontconsole.launcher

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

private const val CALENDAR = "https://www.googleapis.com/auth/calendar.readonly"
private const val TASKS = "https://www.googleapis.com/auth/tasks.readonly"
private val networkSlots = Semaphore(4)

internal fun authorize(context: Context, name: String): AuthorizationResult {
    val request = AuthorizationRequest.builder()
        .setAccount(Account(name, "com.google"))
        .setRequestedScopes(listOf(Scope(CALENDAR), Scope(TASKS)))
        .build()
    return Tasks.await(Identity.getAuthorizationClient(context).authorize(request), 45, TimeUnit.SECONDS)
}

internal fun syncMessage(error: Throwable): String {
    val cause = generateSequence(error) { it.cause }.take(6).last()
    return when {
        cause is ApiException && cause.statusCode == 10 ->
            "Google Cloud에서 Android 앱 ID와 서명 SHA-1을 확인해 주세요."
        cause is ApiException && cause.statusCode == 16 -> "Google 연결을 취소했어요."
        cause is CalendarApiException && cause.status == 403 -> "Google API 사용 설정과 읽기 권한을 확인해 주세요."
        cause is CalendarApiException && cause.status == 401 -> "Google 계정을 다시 연결해 주세요."
        cause is CalendarApiException && cause.status == 429 -> "잠시 후 다시 새로고침해 주세요."
        cause is ApiException -> "Google Play 서비스와 계정 설정을 확인해 주세요. (코드 ${cause.statusCode})"
        else -> "연결 상태를 확인하고 다시 시도해 주세요."
    }
}

private suspend fun <T> request(block: () -> T): Result<T> = networkSlots.withPermit {
    currentCoroutineContext().ensureActive()
    try { Result.success(block()) }
    catch (e: CancellationException) { throw e }
    catch (e: CalendarApiException) {
        if (e.status == 401) throw e
        Result.failure(e)
    }
    catch (e: Exception) { Result.failure(e) }
}

internal fun calendarRange(today: LocalDate): Pair<LocalDate, LocalDate> {
    val start = today.withDayOfMonth(1)
    return start to start.plusMonths(2)
}

// Fetch the two read-only feeds separately so a disabled Tasks API cannot hide valid events.
private suspend fun readFeeds(old: AccountSchedule, auth: AuthorizationResult, zone: ZoneId) = coroutineScope {
    val api = CalendarApi(requireNotNull(auth.accessToken), old.name)
    val (start, end) = calendarRange(LocalDate.now(zone))
    val now = System.currentTimeMillis()
    val tasks = async {
        if (TASKS in auth.grantedScopes) request { api.tasks() } else null
    }
    val list = if (CALENDAR in auth.grantedScopes) request { api.calendars() } else null
    val current = list?.getOrNull()
    val hidden = current?.let { mergeCalendarSelection(old, it) } ?: old.hidden
    val events = current?.filterNot { it.id in hidden }?.map { calendar ->
        async { calendar to request { api.events(calendar, start, end, zone) } }
    }?.awaitAll()
    val eventError = events?.firstNotNullOfOrNull { it.second.exceptionOrNull() }
    val taskResult = tasks.await()
    old.copy(
        calendars = current ?: if (list == null) emptyList() else old.calendars,
        hidden = hidden,
        events = events?.flatMap { (c, response) ->
            response.getOrNull() ?: old.events.filter { it.calendar.id == c.id }
        } ?: if (list == null) emptyList() else old.events,
        error = when {
            list == null -> "일정 읽기 권한이 필요해요."
            list.isFailure -> syncMessage(requireNotNull(list.exceptionOrNull()))
            eventError != null -> syncMessage(eventError)
            else -> null
        },
        updated = if (list == null) 0 else if (current != null && eventError == null) now else old.updated,
        tasks = taskResult?.getOrNull() ?: if (taskResult == null) emptyList() else old.tasks,
        tasksUpdated = if (taskResult == null) 0 else if (taskResult.isSuccess) now else old.tasksUpdated,
        tasksError = if (taskResult == null) "할 일 읽기 권한이 필요해요."
            else taskResult.exceptionOrNull()?.let(::syncMessage)
    )
}

internal suspend fun googleSchedule(context: Context, old: AccountSchedule, auth: AuthorizationResult?,
                                    zone: ZoneId): AccountSchedule {
    val result = auth ?: authorize(context, old.name)
    if (result.hasResolution()) {
        val message = "Google 계정을 다시 연결해 주세요."
        return old.copy(error = message, tasksError = message)
    }
    return try {
        readFeeds(old, result, zone)
    } catch (e: CalendarApiException) {
        if (e.status != 401) throw e
        // A revoked or expired token must not be reused by the silent authorization request.
        val clear = ClearTokenRequest.builder().setToken(requireNotNull(result.accessToken)).build()
        Tasks.await(Identity.getAuthorizationClient(context).clearToken(clear), 15, TimeUnit.SECONDS)
        val retry = authorize(context, old.name)
        if (retry.hasResolution()) throw e
        readFeeds(old, retry, zone)
    }
}
