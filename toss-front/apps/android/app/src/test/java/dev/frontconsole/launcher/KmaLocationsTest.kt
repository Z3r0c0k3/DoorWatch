package dev.frontconsole.launcher

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class KmaLocationsTest {
    private val index = File("src/main/assets/weather/kma-2610.tsv").bufferedReader().use { KmaIndex(it) }

    @Test fun yonginAliasesLocateCityHallInSamgaDong() {
        val hall = index.resolve(commonCities.first())
        assertEquals("용인시", hall.city.name)
        assertEquals("4146152600", hall.dong)
        assertEquals(63 to 120, hall.nx to hall.ny)
        for (alias in listOf("용인", "용인시", "경기도 용인시", "용인시청", "용인특례시", "경기도용인시청")) {
            assertEquals(alias, hall, index.search(alias).first())
        }
        val samga = index.search("용인시 처인구 삼가동").first()
        assertEquals(hall.dong, samga.dong)
        assertEquals(hall.nx to hall.ny, samga.nx to samga.ny)
        assertEquals(37.2494383, samga.city.latitude, 1e-7)
        assertEquals(127.1658531, samga.city.longitude, 1e-7)
    }

    @Test fun recognizesDistrictNamesAndUsesPublishedDistrictGrids() {
        val districts = mapOf("처인구" to (64 to 119), "기흥구" to (62 to 120), "수지구" to (62 to 121))
        for ((district, grid) in districts) {
            val match = index.search(district).first()
            assertEquals("경기도 용인시", match.city.region)
            assertEquals(grid, match.nx to match.ny)
            assertEquals(match, index.search("용인시 $district").first())
            assertEquals(match, index.resolve(match.city))
        }
        assertTrue(index.search("  ").isEmpty())
        assertTrue(index.search("없는 지역명").isEmpty())
        assertEquals("경기도", index.search("경기도 광주시").first().city.region)
    }

    @Test fun allQuickPicksResolveToRealDongCodesOnTheirForecastGrids() {
        val records = File("src/main/assets/weather/kma-2610.tsv").readLines().map { it.split('\t') }
        assertTrue(records.size > 3800)
        val code = Regex("[0-9]{10}")
        assertTrue(records.all { code.matches(it[0]) && it[1].toInt() in 1..149 && it[2].toInt() in 1..253 })
        assertEquals(12, commonCities.size)
        for (city in commonCities) {
            val location = index.resolve(city)
            assertEquals(city.name, location.nx to location.ny, kmaGrid(city.latitude, city.longitude))
            assertEquals(location, index.search(city.name).first())
            assertTrue(city.name, records.any { it[0] == location.dong &&
                it[1].toInt() == location.nx && it[2].toInt() == location.ny })
        }
    }

    @Test fun previouslySavedCoordinatesResolveWithoutInternet() {
        val old = WeatherCity("서울", 37.5665, 126.9780)
        val match = index.resolve(old)
        assertEquals(old, match.city)
        assertEquals(60 to 127, match.nx to match.ny)
        assertTrue(match.dong.startsWith("11"))
    }
}
