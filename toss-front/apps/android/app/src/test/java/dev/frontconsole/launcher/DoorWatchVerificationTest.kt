package dev.frontconsole.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoorWatchVerificationTest {
    private val start = 10_000L

    @Test fun asksForTwoFreshMatchesAtEachPoseInEitherDirection() {
        for (side in listOf(-0.18, 0.18)) {
            val challenge = DoorWatchVerification(start)
            val initial = challenge.prompt
            challenge.sample(true, 0.02, start)
            assertEquals(initial, challenge.prompt)
            challenge.sample(true, 0.01, start + 400)
            val turn = challenge.prompt
            assertTrue(turn != initial)
            challenge.sample(true, side, start + 800)
            assertEquals(turn, challenge.prompt)
            challenge.sample(true, side, start + 1_200)
            assertTrue(challenge.prompt != turn)
            challenge.sample(true, 0.02, start + 1_600)
            assertFalse(challenge.passed)
            challenge.sample(true, 0.01, start + 2_000)
            assertTrue(challenge.passed)
            assertFalse(DoorWatchVerification(start + 2_100).passed)
        }
    }

    @Test fun stillFaceJitterOrChangingSidesCannotPass() {
        for (motion in listOf(listOf(0.0), listOf(0.02, -0.01), listOf(0.0, 0.0, 0.18, -0.18))) {
            val challenge = DoorWatchVerification(start)
            repeat(28) { i -> challenge.sample(true, motion[i % motion.size], start + 400L * i) }
            assertFalse(challenge.passed)
        }
    }

    @Test fun unknownMismatchOrInvalidPoseRequiresAWholeNewGesture() {
        for ((present, turn) in listOf(null to 0.0, false to 0.0, true to Double.NaN, true to 0.6)) {
            val challenge = DoorWatchVerification(start)
            val initial = challenge.prompt
            listOf(0.0, 0.0, 0.16, 0.16, 0.0).forEachIndexed { i, yaw ->
                challenge.sample(true, yaw, start + 400L * i)
            }
            challenge.sample(present, turn, start + 2_000)
            assertEquals(initial, challenge.prompt)
            repeat(2) { challenge.sample(true, 0.0, start + 2_400 + 400L * it) }
            assertFalse(challenge.passed)
            repeat(2) { challenge.sample(true, 0.16, start + 3_200 + 400L * it) }
            repeat(2) { challenge.sample(true, 0.0, start + 4_000 + 400L * it) }
            assertTrue(challenge.passed)
        }
    }

    @Test fun oldFramesBurstsDuplicatesLongPausesAndTimeoutNeverUnlock() {
        val poses = listOf(0.0, 0.0, 0.17, 0.17, 0.0, 0.0)
        val schedules: List<List<Long>> = listOf(
            listOf(-800L, -400, 0, 400, 800, 1_200),
            listOf(0L, 10, 20, 30, 40, 50),
            listOf(0L, 400, 800, 800, 1_200, 1_600),
            listOf(0L, 400, 800, 1_200, 3_000, 3_400),
            listOf(10_000L, 10_400, 10_800, 11_200, 11_600, DoorWatchVerification.TIMEOUT_MS)
        )
        for (times in schedules) {
            val challenge = DoorWatchVerification(start)
            poses.forEachIndexed { i, turn -> challenge.sample(true, turn, start + times[i]) }
            assertFalse(challenge.passed)
        }
    }
}
