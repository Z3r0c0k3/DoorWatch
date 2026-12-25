package dev.frontconsole.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

// data.go.kr/data/15084084/openapi.do (KMA village forecast service 2.0).
internal class KmaKeyException : IOException()
private class KmaNoData : IOException()
private const val KMA_API = "https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0"
private val hhmm = DateTimeFormatter.ofPattern("HHmm", Locale.ROOT)
private val ymd = DateTimeFormatter.BASIC_ISO_DATE

// The portal has issued both plain and percent-encoded forms. A literal '+' is key material.
internal fun encodeKmaKey(key: String): String {
    val raw = key.trim()
    if (raw.length !in 1..512) throw KmaKeyException()
    val decoded = try {
        URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        throw KmaKeyException()
    }
    if (!decoded.matches(Regex("[a-zA-Z0-9_.~+/=-]+"))) throw KmaKeyException()
    return URLEncoder.encode(decoded, "UTF-8")
}

internal suspend fun requestKmaOpenApi(key: String, nx: Int, ny: Int, now: LocalDateTime): WeatherForecast =
    withContext(Dispatchers.IO) {
        val encoded = encodeKmaKey(key)
        readKmaForecast(now) { operation, base ->
            ensureActive()
            val parameters = "?serviceKey=$encoded&pageNo=1&numOfRows=1000&dataType=JSON" +
                "&base_date=${base.format(ymd)}&base_time=${base.format(hhmm)}&nx=$nx&ny=$ny"
            fetchKma("$KMA_API/$operation$parameters")
        }
    }

// Keep platform errors containing the serviceKey URL and response payloads out of exceptions.
private fun fetchKma(url: String): List<JSONObject> {
    val (status, payload) = try {
        val connection = URL(url).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 7_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            val status = connection.responseCode
            val stream = if (status == 200) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val text = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (text.length + count > 512 * 1024) throw IOException()
                    text.append(buffer, 0, count)
                }
                text.toString()
            }
            status to body.orEmpty()
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        throw IOException()
    }
    return kmaItems(status, payload)
}

// The gateway can return XML authentication errors even with dataType=JSON.
internal fun kmaItems(status: Int, payload: String): List<JSONObject> {
    val root = try { JSONObject(payload) } catch (_: JSONException) { null }
    val response = root?.optJSONObject("response")
    val code = response?.optJSONObject("header")?.optString("resultCode")?.toIntOrNull()
        ?: root?.optJSONObject("OpenAPI_ServiceResponse")?.optJSONObject("cmmMsgHeader")
            ?.optString("returnReasonCode")?.toIntOrNull()
        ?: Regex("<(?:returnReasonCode|resultCode)>\\s*(\\d+)").find(payload)?.groupValues?.get(1)?.toIntOrNull()
    when {
        code == 22 || code == 23 || status == 429 -> throw IOException()
        code == 20 || code == 30 || code == 31 || status == 401 || status == 403 -> throw KmaKeyException()
        code == 3 -> throw KmaNoData()
        status != 200 || code != 0 -> throw IOException()
    }
    val items = response?.optJSONObject("body")?.optJSONObject("items")?.optJSONArray("item")
        ?: throw KmaNoData()
    if (items.length() == 0) throw KmaNoData()
    return (0 until items.length()).mapNotNull { items.optJSONObject(it) }
}

private fun kmaPrecipitation(code: Int?) = when (code) {
    1, 5 -> Sky.RAIN
    2, 6 -> Sky.MIXED
    3, 7 -> Sky.SNOW
    4 -> Sky.SHOWER
    else -> null
}

private fun kmaCloud(code: Int?) = when (code) {
    1 -> Sky.CLEAR
    3 -> Sky.MOSTLY
    4 -> Sky.CLOUDY
    else -> Sky.UNKNOWN
}

private fun Double?.temperature() = this?.takeIf { it in -80.0..65.0 }?.roundToInt()

// All timestamps are Korea local time. Roll over the date along with the publication hour.
internal fun readKmaForecast(
    now: LocalDateTime, load: (operation: String, base: LocalDateTime) -> List<JSONObject>
): WeatherForecast {
    val hour = now.minusMinutes(10).truncatedTo(ChronoUnit.HOURS)
    val today = now.format(ymd)
    val current = try {
        load("getUltraSrtNcst", hour)
    } catch (_: KmaNoData) {
        // Some hours arrive later than the first ten-minute update.
        load("getUltraSrtNcst", hour.minusHours(1))
    }.associate { it.optString("category") to it.optDouble("obsrValue") }
    val temperature = current["T1H"].temperature() ?: throw KmaNoData()

    // New runs start at 02, 05, ..., 23. The 23:00 run starts with tomorrow's
    // midnight, so keep the 20:00 run until today's last hour has elapsed.
    var base = hour.minusHours(((hour.hour + 1) % 3).toLong())
    if (base.hour == 23 && base.toLocalDate() == now.toLocalDate()) base = base.minusHours(3)
    fun dayForecast(at: LocalDateTime) = load("getVilageFcst", at).filter { it.optString("fcstDate") == today }
    val rows = try {
        dayForecast(base)
    } catch (_: KmaNoData) {
        dayForecast(base.minusHours(3))
    }
    fun List<JSONObject>.extreme(category: String) =
        firstOrNull { it.optString("category") == category }?.optDouble("fcstValue").temperature()
    var low = rows.extreme("TMN")
    var high = rows.extreme("TMX")
    // Later releases drop the morning low and then the afternoon high. Use actual
    // TMN/TMX from today's morning run, never extrema of just the remaining hours.
    val morning = now.toLocalDate().atTime(2, 0)
    if (base > morning && (low == null || high == null)) {
        try {
            val early = dayForecast(morning)
            low = low ?: early.extreme("TMN")
            high = high ?: early.extreme("TMX")
        } catch (e: KmaKeyException) {
            throw e
        } catch (_: IOException) {
            // Temperatures are optional if the earlier run has expired.
        }
    }
    // HHmm is a zero-padded string, which is not a JSON numeric literal.
    val hours = rows.groupBy { it.optString("fcstTime").toIntOrNull() ?: -1 }
        .filterKeys { it in (now.hour * 100)..2300 && it % 100 == 0 }
        .toSortedMap().values.map { group ->
            group.associate { it.optString("category") to it.optInt("fcstValue", -1) }
        }
    if (hours.isEmpty()) throw KmaNoData()
    val sky = kmaPrecipitation(current["PTY"]?.toInt())
        ?: kmaCloud(hours.firstNotNullOfOrNull { it["SKY"] })
    val skies = hours.map { kmaPrecipitation(it["PTY"]) ?: kmaCloud(it["SKY"]) }
    val chance = hours.mapNotNull { it["POP"] }.filter { it in 0..100 }.maxOrNull()
    return WeatherForecast(now, temperature, sky, now.hour in 6..18, low, high, chance,
        weatherMessage(sky, temperature, skies, chance), source = WeatherSource.DATA_GO_KR)
}
