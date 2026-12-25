package dev.frontconsole.launcher

import org.junit.Assert.*
import org.junit.Test

class DoorWatchPresenceTest {
    private val owner = DoorWatchFaceTemplate.from(FloatArray(128).also { it[0] = 1f })
    private val profile = DoorWatchFaceProfile.decode(owner.encode())

    @Test fun liveEmptyFramesCountEvenInDarkness() {
        for (luma in listOf(0.0, 5.0, 18.0, 34.0, 35.0, 100.0, 235.0)) {
            val reading = requireNotNull(FaceRead.scene(0, luma, false))
            assertEquals(false, reading.matches(profile))
            assertNull(FaceRead.scene(1, luma, false))
            assertNull(FaceRead.scene(2, luma, false)!!.matches(profile))
        }
        assertEquals(false, FaceRead("too small").matches(profile))
        assertNull(FaceRead("failure", unavailable = true).matches(profile))
        assertEquals(true, FaceRead("", owner).matches(profile))
    }

    @Test fun fiveSecondsDoNotBecomeOneMinuteOfWaiting() {
        val samples = DoorWatchPresence()
        val dark = FaceRead.scene(0, 15.0, false)!!
        var now = 0L
        var count = 0
        while (now < 6_000L) {
            samples.sample(dark.matches(profile), now, now)
            assertEquals(false, samples.current(now))
            val remaining = samples.acknowledge(counting = true, now = now)
            if (count++ == 0) assertEquals(5, remaining)
            if (remaining == 0) break
            now += samples.nextPoll(now)
        }
        assertTrue(now in 5_000L..5_100L)
        // A poll alone never asserts that the server changed mode.
        assertNull(samples.acknowledge(false, now))
        assertEquals(DoorWatchPresence.POLL_MS, samples.nextPoll(now))
    }

    @Test fun reappearanceAndHeldOrStaleFramesResetTheCountdown() {
        val samples = DoorWatchPresence()
        assertTrue(samples.sample(false, 1L, 1L))
        assertFalse(samples.sample(false, 401L, 401L))
        assertEquals(5, samples.acknowledge(true, 410L))
        assertEquals(3, samples.acknowledge(true, 2_410L))
        assertTrue(samples.sample(true, 2_420L, 2_420L))
        assertNull(samples.acknowledge(false, 2_450L))
        assertTrue(samples.sample(null, 2_500L, 2_500L))
        assertNull(samples.current(2_500L))
        assertTrue(samples.sample(false, 3_000L, 3_000L))
        assertEquals(5, samples.acknowledge(true, 3_000L))
        assertNull(samples.current(5_001L))
        assertEquals(5, samples.acknowledge(true, 9_000L))
        samples.reset()
        assertNull(samples.current(9_001L))
        assertEquals(900L, samples.nextPoll(9_001L))
    }
}
