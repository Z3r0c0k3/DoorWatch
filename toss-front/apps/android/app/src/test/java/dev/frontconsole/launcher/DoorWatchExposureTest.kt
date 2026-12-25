package dev.frontconsole.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DoorWatchExposureTest {
    private fun DoorWatchExposurePolicy.series(luma: Double, start: Long): Int? {
        assertNull(observe(luma, start))
        assertNull(observe(luma, start + 400))
        return observe(luma, start + 800)
    }

    @Test fun darkFramesRaiseOneIndexAtATimeAndStopAtOneEv() {
        val exposure = DoorWatchExposurePolicy(0, 12, 1.0 / 3)
        assertEquals(1, exposure.series(20.0, 0))
        for (time in 1_200L..2_400L step 400L) assertNull(exposure.observe(20.0, time))
        assertEquals(2, exposure.series(20.0, 2_800))
        assertEquals(3, exposure.series(20.0, 5_600))
        assertNull(exposure.series(20.0, 8_400))
        assertEquals(3, exposure.target)
    }

    @Test fun temporaryShadeInvalidFramesAndCameraGapsBreakTheStreak() {
        val exposure = DoorWatchExposurePolicy(0, 5, 0.5)
        assertNull(exposure.observe(20.0, 0))
        assertNull(exposure.observe(20.0, 400))
        assertNull(exposure.observe(20.0, 400))
        assertNull(exposure.observe(55.0, 800))
        assertNull(exposure.observe(20.0, 1_200))
        assertNull(exposure.observe(Double.NaN, 1_600))
        assertNull(exposure.observe(20.0, 2_000))
        assertNull(exposure.observe(20.0, 2_400))
        assertEquals(1, exposure.series(20.0, 5_000))
    }

    @Test fun steadyMidtonesDoNotUndoBoostAndNormalLightRestoresPreviousIndex() {
        val exposure = DoorWatchExposurePolicy(-2, 6, 0.5)
        assertEquals(-1, exposure.series(30.0, 0))
        assertNull(exposure.series(130.0, 1_200))
        assertNull(exposure.series(70.0, 2_800))
        assertEquals(0, exposure.series(30.0, 4_000))
        assertNull(exposure.observe(110.0, 6_800))
        assertNull(exposure.observe(70.0, 7_200))
        assertEquals(-2, exposure.series(110.0, 7_600))
        assertNull(exposure.series(110.0, 10_400))
    }

    @Test fun smallerDeviceRangeAndPreexistingCompensationAreRespected() {
        for (exposure in listOf(
            DoorWatchExposurePolicy(0, 1, 0.25),
            DoorWatchExposurePolicy(3, 8, 0.25),
            DoorWatchExposurePolicy(-4, 8, 0.75)
        )) {
            assertEquals(exposure.original + 1, exposure.series(5.0, 0))
            assertNull(exposure.series(5.0, 2_800))
        }
    }

    @Test fun unsupportedOrExcessivelyCoarseStepsNeverChangeExposure() {
        for (step in listOf(0.0, -0.5, Double.NaN, Double.POSITIVE_INFINITY, 2.0)) {
            assertNull(DoorWatchExposurePolicy(0, 10, step).series(10.0, 0))
        }
        assertNull(DoorWatchExposurePolicy(0, 0, 0.5).series(10.0, 0))
        assertNull(DoorWatchExposurePolicy(3, 8, 0.5).series(10.0, 0))
    }
}
