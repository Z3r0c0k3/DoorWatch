package dev.frontconsole.launcher

import java.time.LocalDateTime
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class WeatherTest {
    private val time = LocalDateTime.parse("2026-12-15T21:30")
    private val observation = """
        <a class="updated-at" title="한국시간">
          <span>12.15.(화) 21:20</span> 현재</a>
        <span class="wic DB00 large"></span>
        <span class="tmp">7.9<small>℃</small></span>
        <span class="sym-ic sunrise with-txt">일출</span> <span>07:38</span>
        <span class="sym-ic sunset with-txt">일몰</span> <span>17:14</span>
    """
    private fun hourly(pty: Int = 0, pop: String = "15") = """
        const rawDailyItems = [
            {"date":"2026-12-15","tmnText":"-2℃","tmxText":"10℃","items":[
                {"time":"21시","weatherText":"비","pty":1,"pop":"100"},
                {"time":"22시","weatherIcon":"DB01_N","pty":0,"pop":null},
                {"time":"0시","weatherText":"맑음","pty":$pty,"pop":"$pop"}
            ]},
            {"date":"2026-12-16","items":[{"time":"01시","pty":3,"pop":"100"}]}
        ]; const unrelated = false;
    """

    @Test fun todayExcludesPastRainAndTomorrowSnow() {
        val result = parseNuri(observation, hourly(), time)
        assertEquals("하늘이 맑고 깨끗해요", result.message)
        assertEquals(15, result.chance)
        assertEquals(-2, result.low)
        assertEquals(10, result.high)
        assertEquals(8, result.temperature)
        assertFalse(result.daylight)
        assertEquals(WeatherSource.NURI, result.source)
    }

    @Test fun midnightIsTheLastForecastSlotOfThisDay() {
        fun read(pty: Int, pop: String = "15") = parseNuri(observation, hourly(pty, pop), time)
        assertEquals("오늘은 비가 올 것 같아요", read(1).message)
        assertEquals("오늘은 눈이 올 것 같아요", read(3).message)
        assertEquals("오늘은 소나기가 올 수 있어요", read(4).message)
        assertEquals("비가 올 수 있어요", read(0, "70").message)
        assertNull(read(0, "-").chance)
    }

    @Test fun aForecastIsNotPresentedAsRainAlreadyFalling() {
        val late = time.withHour(23).withMinute(5)
        val wet = parseNuri(observation, hourly(1), late)
        assertEquals(Sky.RAIN, wet.sky)
        assertEquals("오늘은 비가 올 것 같아요", wet.message)
        val rainy = observation.replace("DB00 large\"></span>", "DB05 large\">비</span>")
        assertEquals("지금 비가 내려요", parseNuri(rainy, hourly(1), late).message)
    }

    @Test fun previousMidnightObservationIsAcceptedButStaleResponsesAreRejected() {
        val morning = time.plusDays(1).toLocalDate().atStartOfDay()
        val result = parseNuri(observation.replace("21:20", "23:50"), hourly(), morning)
        assertFalse(result.daylight)
        assertNull(result.low)
        assertNull(result.high)
        assertEquals(100, result.chance)
        assertThrows(IOException::class.java) { parseNuri(observation, hourly(), time.plusDays(2)) }
        assertThrows(IOException::class.java) { parseNuri("invalid", hourly(), time) }
        assertThrows(IOException::class.java) { parseNuri(observation, "no data", time) }
    }

    @Test fun cachedForecastIsBoundToTheCityAndDay() {
        val latest = parseNuri(observation, hourly(), time)
        val city = commonCities.first()
        val saved = latest.save(city)
        assertEquals(latest, WeatherForecast.load(saved, city))
        assertThrows(IllegalArgumentException::class.java) { WeatherForecast.load(saved, commonCities.last()) }
        assertTrue(latest.usable(LocalDateTime.parse("2026-12-15T23:58")))
        assertFalse(latest.usable(LocalDateTime.parse("2026-12-16T00:00")))
        assertFalse(latest.copy(time = latest.time.minusHours(7)).usable(latest.time))
    }
}
