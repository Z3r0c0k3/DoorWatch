package dev.frontconsole.launcher

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

// Public data used by the two panels on KMA's 날씨누리 homepage.
// This route has no credentials. It does not depend on the discontinued RSS service.
private const val BASE = "https://www.weather.go.kr/w/wnuri-fct2021/main/"

private fun panel(path: String, location: KmaLocation): String {
    require(location.dong.matches(Regex("[0-9]{10}")))
    val url = BASE + path + "&unit=m%2Fs&code=" + location.dong +
        "&lat=" + location.city.latitude + "&lon=" + location.city.longitude
    val connection = URL(url).openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 6_000
        connection.readTimeout = 9_000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        if (connection.responseCode != 200) throw IOException("KMA weather unavailable")
        return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    } finally {
        connection.disconnect()
    }
}

internal suspend fun requestNuri(location: KmaLocation) = withContext(Dispatchers.IO) {
    val current = async { panel("current-weather.do?aws=N", location) }
    val hourly = panel("digital-forecast.do?hr1=Y", location)
    parseNuri(current.await(), hourly, LocalDateTime.now(koreaTime))
}

private fun String.extract(pattern: String): String? =
    Regex(pattern).find(this)?.groupValues?.get(1)

private fun String.degrees() = removeSuffix("℃").trim().toDoubleOrNull()
    ?.takeIf { it in -80.0..65.0 }?.roundToInt()

private fun skyOf(label: String, icon: String, precipitation: Int = 0): Sky {
    val text = label.replace(" ", "")
    return when {
        text.contains("번개") || text.contains("뇌우") -> Sky.STORM
        precipitation in listOf(2, 6) || text.contains("비") && text.contains("눈") -> Sky.MIXED
        precipitation in listOf(3, 7) || text.contains("눈") -> Sky.SNOW
        precipitation == 4 || text.contains("소나기") -> Sky.SHOWER
        precipitation in listOf(1, 5) || text.contains("비") -> Sky.RAIN
        text.contains("안개") -> Sky.FOG
        text.contains("흐림") || icon.startsWith("DB04") -> Sky.CLOUDY
        text.contains("구름많") || icon.startsWith("DB03") -> Sky.MOSTLY
        text.contains("구름조금") || icon.startsWith("DB02") -> Sky.PARTLY
        text.contains("맑") || icon.startsWith("DB01") -> Sky.CLEAR
        else -> Sky.UNKNOWN
    }
}

private fun todayData(html: String, date: LocalDate): JSONObject {
    // Read only the JSON array. Never execute the website's JavaScript.
    val start = Regex("""\brawDailyItems\s*=\s*(?=\[)""").find(html)
        ?: throw IOException("KMA forecast unavailable")
    val items = JSONTokener(html.substring(start.range.last + 1)).nextValue() as? JSONArray
        ?: throw IOException("KMA forecast unavailable")
    for (i in 0 until items.length()) {
        val day = items.getJSONObject(i)
        if (day.getString("date") == date.toString()) return day
    }
    throw IOException("KMA forecast out of date")
}

internal fun parseNuri(current: String, hourly: String, now: LocalDateTime): WeatherForecast {
    val date = now.toLocalDate()
    val daily = todayData(hourly, date)
    val temp = current.extract("""class="tmp"[^>]*>\s*([-+\d.]+)""")?.degrees()
        ?: throw IOException("Missing temperature")
    val stamp = Regex("""class="updated-at"[^>]*>\s*<span>\s*(\d{1,2})\.(\d{1,2})\..*?\s(\d\d?:\d\d)""")
        .find(current)?.groupValues ?: throw IOException("Missing observation time")
    val observationDate = listOf(date, date.minusDays(1)).firstOrNull {
        it.monthValue == stamp[1].toInt() && it.dayOfMonth == stamp[2].toInt()
    } ?: throw IOException("Old observation")
    val observation = observationDate.atTime(LocalTime.parse(stamp[3].padStart(5, '0')))
    require(!observation.isBefore(now.minusHours(2)) && !observation.isAfter(now.plusMinutes(10)))

    val weather = current.extract("""class="wic [^"]*large[^"]*"[^>]*>\s*([^<]*)""").orEmpty()
    val icon = current.extract("""class="wic ([A-Z0-9_]+)\s+large""").orEmpty()
    val observed = skyOf(weather, icon)
    val items = daily.getJSONArray("items")
    val skies = mutableListOf<Sky>()
    var chance: Int? = null
    for (i in 0 until items.length()) {
        val item = items.getJSONObject(i)
        // KMA labels the final hour of a day 0시.
        val hour = item.getString("time").substringBefore("시").trim().toIntOrNull() ?: continue
        if (hour != 0 && hour <= now.hour) continue
        val sky = if (item.optBoolean("lgtExists")) Sky.STORM
            else skyOf(item.optString("weatherText"), item.optString("weatherIcon"), item.optInt("pty", 0))
        skies.add(sky)
        val pop = item.optString("pop").removeSuffix("%").toIntOrNull()
        if (pop != null && pop in 0..100) chance = maxOf(chance ?: 0, pop)
    }
    require(skies.isNotEmpty())
    // Many stations report temperature without a sky observation (DB00).
    // Use the next forecast for the icon without announcing future rain as current.
    val sky = if (observed == Sky.UNKNOWN) skies.first() else observed
    val messageSky = if (sky in listOf(Sky.RAIN, Sky.SNOW, Sky.SHOWER, Sky.MIXED, Sky.STORM)) observed else sky
    fun sunlight(name: String, fallback: Int): LocalTime {
        val text = current.extract("""$name with-txt"[^>]*>[^<]*</span>\s*<span>\s*(\d\d:\d\d)""")
        return if (text == null) LocalTime.of(fallback, 0) else LocalTime.parse(text)
    }
    val daylight = now.toLocalTime() >= sunlight("sunrise", 6) && now.toLocalTime() < sunlight("sunset", 18)
    return WeatherForecast(now, temp, sky, daylight, daily.optString("tmnText").degrees(),
        daily.optString("tmxText").degrees(), chance, weatherMessage(messageSky, temp, skies, chance))
}
