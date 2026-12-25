package dev.frontconsole.launcher

import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

internal val koreaTime = ZoneId.of("Asia/Seoul")

internal data class WeatherCity(val name: String, val latitude: Double, val longitude: Double,
                                val region: String = "") {
    init {
        require(name.isNotBlank() && latitude in -90.0..90.0 && longitude in -180.0..180.0)
    }

    fun save() = JSONObject().put("name", name).put("latitude", latitude).put("longitude", longitude)
        .put("region", region).toString()

    companion object {
        fun load(data: JSONObject) = WeatherCity(data.getString("name"), data.getDouble("latitude"),
            data.getDouble("longitude"), data.optString("region"))
    }
}

internal enum class Sky(val label: String) {
    CLEAR("맑음"), PARTLY("구름 조금"), MOSTLY("구름 많음"), CLOUDY("흐림"), FOG("안개"),
    RAIN("비"), SNOW("눈"), MIXED("비 또는 눈"), SHOWER("소나기"), STORM("뇌우"), UNKNOWN("날씨")
}

internal enum class WeatherSource(val label: String, val link: String) {
    NURI("기상청 날씨누리", "https://www.weather.go.kr/w/index.do"),
    DATA_GO_KR("기상청 OpenAPI", "https://www.data.go.kr/data/15084084/openapi.do")
}

internal data class WeatherForecast(
    val time: LocalDateTime, val temperature: Int, val sky: Sky, val daylight: Boolean,
    val low: Int?, val high: Int?, val chance: Int?, val message: String,
    val source: WeatherSource = WeatherSource.NURI
) {
    fun usable(now: LocalDateTime) = now.toLocalDate() == time.toLocalDate() &&
        !time.isAfter(now.plusMinutes(15)) && now.isBefore(time.plusHours(6))

    fun save(city: WeatherCity): String = JSONObject()
        .put("city", city.save()).put("time", time.toString()).put("temperature", temperature)
        .put("sky", sky.name).put("daylight", daylight).put("low", low).put("high", high)
        .put("chance", chance).put("message", message).put("source", source.name).toString()

    companion object {
        fun load(data: String, city: WeatherCity): WeatherForecast {
            val item = JSONObject(data)
            require(WeatherCity.load(JSONObject(item.getString("city"))) == city)
            fun number(key: String) = if (item.isNull(key)) null else item.getInt(key)
            return WeatherForecast(LocalDateTime.parse(item.getString("time")), item.getInt("temperature"),
                Sky.valueOf(item.getString("sky")), item.getBoolean("daylight"), number("low"),
                number("high"), number("chance"), item.getString("message"),
                WeatherSource.valueOf(item.getString("source")))
        }
    }
}

internal fun weatherMessage(sky: Sky, temperature: Int, skies: List<Sky>, chance: Int?): String = when {
    sky == Sky.STORM -> "천둥과 번개가 쳐요"
    sky == Sky.SNOW -> "지금 눈이 내려요"
    sky == Sky.MIXED -> "지금 비나 눈이 내려요"
    sky == Sky.SHOWER -> "지금 소나기가 내려요"
    sky == Sky.RAIN -> "지금 비가 내려요"
    Sky.STORM in skies -> "천둥과 번개가 칠 수 있어요"
    Sky.MIXED in skies || (Sky.SNOW in skies && (Sky.RAIN in skies || Sky.SHOWER in skies)) ->
        "오늘은 비나 눈이 올 것 같아요"
    Sky.SNOW in skies -> "오늘은 눈이 올 것 같아요"
    Sky.SHOWER in skies -> "오늘은 소나기가 올 수 있어요"
    Sky.RAIN in skies -> "오늘은 비가 올 것 같아요"
    (chance ?: 0) >= 50 -> if (temperature <= 1) "비나 눈이 올 수 있어요" else "비가 올 수 있어요"
    sky == Sky.FOG -> "안개가 끼어 있어요"
    temperature <= 0 -> "따뜻하게 입고 나가세요"
    temperature >= 30 -> "오늘은 무척 더워요"
    sky == Sky.CLEAR -> "하늘이 맑고 깨끗해요"
    sky == Sky.PARTLY -> "구름이 조금 떠 있어요"
    sky == Sky.MOSTLY -> "오늘은 구름이 많아요"
    sky == Sky.CLOUDY -> "오늘은 하늘이 흐려요"
    else -> "지금 기온은 ${temperature}°예요"
}
