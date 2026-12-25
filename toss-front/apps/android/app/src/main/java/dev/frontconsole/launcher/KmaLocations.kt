package dev.frontconsole.launcher

import android.content.Context
import java.io.Reader
import kotlin.math.*

internal data class KmaLocation(val city: WeatherCity, val dong: String, val nx: Int, val ny: Int)

// City centres use a representative administrative dong in the same 5 km cell.
// Yongin City Hall is in Samga-dong. Its coordinates differ from the dong office.
private val quickLocations = listOf(
    KmaLocation(WeatherCity("용인시", 37.2411, 127.1776, "경기도 · 용인시청"), "4146152600", 63, 120),
    KmaLocation(WeatherCity("수원", 37.2636, 127.0286, "경기도 수원시"), "4111573000", 61, 120),
    KmaLocation(WeatherCity("서울", 37.5665, 126.9780, "서울특별시"), "1114052000", 60, 127),
    KmaLocation(WeatherCity("인천", 37.4563, 126.7052, "인천광역시"), "2820053000", 55, 124),
    KmaLocation(WeatherCity("성남", 37.4201, 127.1262, "경기도 성남시"), "4113165000", 62, 124),
    KmaLocation(WeatherCity("화성", 37.1994, 126.8311, "경기도 화성시"), "4159125600", 57, 119),
    KmaLocation(WeatherCity("대전", 36.3504, 127.3845, "대전광역시"), "3017064000", 67, 100),
    KmaLocation(WeatherCity("대구", 35.8714, 128.6014, "대구광역시"), "2711051700", 89, 91),
    KmaLocation(WeatherCity("광주", 35.1595, 126.8526, "광주광역시"), "1224074500", 58, 74),
    KmaLocation(WeatherCity("부산", 35.1796, 129.0756, "부산광역시"), "2647069000", 98, 76),
    KmaLocation(WeatherCity("울산", 35.5395, 129.3114, "울산광역시"), "3114051000", 102, 84),
    KmaLocation(WeatherCity("제주", 33.4996, 126.5312, "제주특별자치도 제주시"), "5011053000", 53, 38)
)
internal val commonCities = quickLocations.map { it.city }

// Source: 기상청 단기예보 조회서비스, 2610 격자·경위도 (공공누리 제1유형).
// https://www.data.go.kr/data/15084084/openapi.do
// TSV: forecast dong, X, Y, latitude, longitude, name, parent names.
// For a district centre, use a nearby dong from the district, preferring its grid.
// Two offshore rows without coordinates are excluded.
internal class KmaIndex(reader: Reader) {
    private val entries = reader.readLines().map { line ->
        val fields = line.split('\t')
        val city = WeatherCity(fields[5], fields[3].toDouble(), fields[4].toDouble(), fields[6])
        KmaLocation(city, fields[0], fields[1].toInt(), fields[2].toInt())
    }

    fun search(query: String): List<KmaLocation> {
        val normalized = query.trim().replace("특례시", "시").replace("시청", "시")
            .replace("구청", "구").replace("군청", "군")
        val terms = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return emptyList()
        val key = terms.joinToString("")
        val quick = quickLocations.filter {
            val name = it.city.name
            val full = it.city.region.replace(" · ", "").replace(" ", "").removeSuffix("청")
            key == name || key == name.removeSuffix("시") || key == full ||
                (key == name + "시" && name != "광주")
        }
        val matches = entries.mapNotNull { item ->
            val name = item.city.name
            val full = item.city.region.replace(" ", "") + name
            val rank = when {
                name == key || full == key -> 0
                full.endsWith(key) -> 1
                name.startsWith(key) -> 2
                full.contains(key) || terms.all { full.contains(it) } -> 3
                else -> return@mapNotNull null
            }
            rank to item
        }.sortedBy { it.first }.map { it.second }
        return (quick + matches).distinctBy { it.city }.take(30)
    }

    fun resolve(city: WeatherCity): KmaLocation {
        quickLocations.find { it.city == city }?.let { return it }
        entries.find { it.city == city }?.let { return it }
        // Older installations saved latitude/longitude from the online geocoder.
        val (x, y) = kmaGrid(city.latitude, city.longitude)
        val nearest = entries.minBy { entry ->
            val lat = entry.city.latitude - city.latitude
            val lon = (entry.city.longitude - city.longitude) * .8
            lat * lat + lon * lon
        }
        return KmaLocation(city, nearest.dong, x, y)
    }
}

// Lambert conformal conic parameters from KMA's short-range forecast guide.
// Use the published X/Y columns directly when the user picked an indexed place.
internal fun kmaGrid(latitude: Double, longitude: Double): Pair<Int, Int> {
    val lat1 = Math.toRadians(30.0)
    val lat2 = Math.toRadians(60.0)
    fun tangent(angle: Double) = tan(PI / 4 + angle / 2)
    val n = ln(cos(lat1) / cos(lat2)) / ln(tangent(lat2) / tangent(lat1))
    val scale = 6371.00877 / 5 * cos(lat1) * tangent(lat1).pow(n) / n
    fun radius(degrees: Double) = scale / tangent(Math.toRadians(degrees)).pow(n)
    val theta = Math.toRadians(longitude - 126.0) * n
    val r = radius(latitude)
    return (43 + r * sin(theta)).roundToInt() to (136 + radius(38.0) - r * cos(theta)).roundToInt()
}

private var cachedIndex: KmaIndex? = null

@Synchronized
private fun index(context: Context): KmaIndex =
    cachedIndex ?: context.assets.open("weather/kma-2610.tsv").bufferedReader().use { KmaIndex(it) }
        .also { cachedIndex = it }

internal fun findKmaLocations(context: Context, query: String): List<KmaLocation> = index(context).search(query)
internal fun kmaLocation(context: Context, city: WeatherCity): KmaLocation =
    quickLocations.find { it.city == city } ?: index(context).resolve(city)
