package dev.frontconsole.launcher

import android.app.Application
import androidx.compose.runtime.*
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDateTime

internal data class WeatherState(
    val city: WeatherCity = commonCities.first(),
    val forecast: WeatherForecast? = null,
    val loading: Boolean = true,
    val offline: Boolean = false,
    val configured: Boolean = false,
    val notice: String? = null
) {
    val summary get() = when {
        forecast == null -> if (loading) "날씨를 불러오고 있어요" else "날씨를 불러오지 못했어요"
        offline -> "저장된 예보를 보고 있어요"
        else -> forecast.message
    }
}

internal class WeatherModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.consoleSettings
    // Do not reuse a cached Open-Meteo temperature or the old auto-selected Seoul location.
    private val cityKey = stringPreferencesKey("kma_city")
    private val cacheKey = stringPreferencesKey("kma_forecast")
    private val key = DeviceSecret(application, "kma-key.bin", "frontconsole.weather.kma")
    var state by mutableStateOf(WeatherState())
        private set
    private var refreshAfter = LocalDateTime.MIN
    private var initialized = false

    init {
        viewModelScope.launch {
            val saved = try { prefs.data.first() } catch (_: IOException) { null }
            val city = saved?.get(cityKey)?.let { runCatching { WeatherCity.load(JSONObject(it)) }.getOrNull() }
                ?: commonCities.first()
            val now = LocalDateTime.now(koreaTime)
            val configured = withContext(Dispatchers.IO) { runCatching { key.read() != null }.getOrDefault(false) }
            val cached = saved?.get(cacheKey)?.let { runCatching { WeatherForecast.load(it, city) }.getOrNull() }
                ?.takeIf { it.usable(now) && (it.source == WeatherSource.DATA_GO_KR) == configured }
            state = WeatherState(city, cached, loading = false, configured = configured)
            refreshAfter = cached?.time?.plusMinutes(30) ?: LocalDateTime.MIN
            initialized = true
            refresh()
        }
    }

    suspend fun search(query: String) = withContext(Dispatchers.Default) {
        findKmaLocations(getApplication(), query).map { it.city }
    }

    private suspend fun publish(result: WeatherForecast) {
        require(result.usable(LocalDateTime.now(koreaTime)))
        val city = state.city
        state = state.copy(forecast = result, loading = false, offline = false)
        refreshAfter = result.time.plusMinutes(30)
        prefs.edit {
            it[cityKey] = city.save()
            it[cacheKey] = result.save(city)
            it.remove(stringPreferencesKey("weather_city"))
            it.remove(stringPreferencesKey("weather_forecast"))
        }
    }

    fun setServiceKey(input: String?) {
        if (!initialized || state.loading) return
        if (input == null) {
            state = state.copy(loading = true)
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) { key.clear() }
                    state = WeatherState(city = state.city, loading = false)
                    refresh(force = true)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    state = state.copy(loading = false, notice = "인증키를 삭제하지 못했어요.")
                }
            }
            return
        }
        // Check the new key with a real read before replacing a working one.
        state = state.copy(loading = true, notice = null)
        viewModelScope.launch {
            try {
                val location = withContext(Dispatchers.IO) { kmaLocation(getApplication(), state.city) }
                val result = requestKmaOpenApi(input, location.nx, location.ny, LocalDateTime.now(koreaTime))
                withContext(Dispatchers.IO) { key.save(input.trim()) }
                state = state.copy(configured = true)
                publish(result)
            } catch (e: CancellationException) { throw e }
            catch (_: KmaKeyException) {
                state = state.copy(loading = false, notice = "인증키와 단기예보 조회서비스 승인 상태를 확인해 주세요.")
            } catch (_: Exception) {
                state = state.copy(loading = false, notice = "OpenAPI 연결에 실패했어요. 잠시 후 다시 시도해 주세요.")
            }
        }
    }

    fun refresh(force: Boolean = false, city: WeatherCity = state.city) {
        if (!initialized || state.loading) return
        val now = LocalDateTime.now(koreaTime)
        val changed = city != state.city
        if (changed || state.forecast?.usable(now) == false) {
            state = WeatherState(city, configured = state.configured)
        } else if (!force && now < refreshAfter) return
        state = state.copy(loading = true, notice = null)
        viewModelScope.launch {
            try {
                if (changed) prefs.edit {
                    it[cityKey] = city.save()
                    it.remove(cacheKey)
                }
                val location = withContext(Dispatchers.IO) { kmaLocation(getApplication(), city) }
                val direct = if (!state.configured) null else try {
                    val token = withContext(Dispatchers.IO) { requireNotNull(key.read()) }
                    requestKmaOpenApi(token, location.nx, location.ny, now)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    state = state.copy(notice = if (e is KmaKeyException) "OpenAPI 인증키를 확인해 주세요."
                        else "OpenAPI 응답이 없어 날씨누리로 다시 조회했어요.")
                    null
                }
                publish(direct ?: requestNuri(location))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                state = state.copy(loading = false, offline = true)
                refreshAfter = now.plusMinutes(5)
            }
        }
    }
}

// Clock widgets and their dialog share one model. Poll only while the launcher is visible.
@Composable
internal fun weatherModel(): WeatherModel {
    val model = viewModel<WeatherModel>()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                model.refresh()
                delay(60_000)
            }
        }
    }
    return model
}
