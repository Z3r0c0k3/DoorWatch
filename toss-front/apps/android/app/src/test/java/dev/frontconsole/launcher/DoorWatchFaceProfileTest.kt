package dev.frontconsole.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DoorWatchFaceProfileTest {
    private fun sample(x: Float, y: Float) = DoorWatchFaceTemplate.from(
        FloatArray(DoorWatchFaceTemplate.DIMENSIONS).also { it[0] = x; it[1] = y }
    )

    private val front = sample(1f, 0f)
    private val other = sample(-1f, 0f)

    @Test fun oldRegistrationRemainsUsableAtAnyValidAngle() {
        val old = DoorWatchFaceProfile.decode(front.encode())
        for (turn in listOf(-0.25, 0.0, 0.25)) {
            assertTrue(old.matches(front, turn))
            assertFalse(old.matches(other, turn))
        }
        assertTrue(runCatching { DoorWatchFaceProfile.decode("sface-2021dec-v2:NaN,invalid") }.isFailure)
    }

    @Test fun actualOppositeTurnsAreRequiredAndViewChosenBeforeMatching() {
        for (direction in listOf(-1, 1)) {
            val session = DoorWatchFaceProfile.Enrollment()
            repeat(12) { assertNull(session.add(front, 0.0)) }
            val first = sample(3f, direction * 4f)
            val second = sample(3f, direction * -4f)
            repeat(5) { assertNull(session.add(other, 0.18 * direction)) }
            repeat(2) { assertNull(session.add(first, 0.18 * direction)) }
            session.interrupt()
            repeat(6) { assertNull(session.add(first, 0.18 * direction)) }
            repeat(2) { assertNull(session.add(second, -0.18 * direction)) }
            val profile = requireNotNull(session.add(second, -0.18 * direction))
            val stored = DoorWatchFaceProfile.decode(profile.encode())
            val turned = sample(0.3f, direction * 0.95f)
            assertFalse(front.matches(turned))
            assertTrue(stored.matches(turned, 0.15 * direction))
            assertFalse(stored.matches(turned, -0.18 * direction))
            assertFalse(stored.matches(turned, 0.0))
            assertFalse(stored.matches(other, 0.18 * direction))
        }
    }

    @Test fun angleMeasurementIsStableUnderScaleAndRoll() {
        fun turn(vararg points: Float) = DoorWatchFaceQuality.turn(FloatArray(4) + points)
        assertEquals(0.15, requireNotNull(turn(0f, 0f, 40f, 0f, 26f, 10f)), 1e-6)
        assertEquals(0.15, requireNotNull(turn(0f, 0f, 60f, 80f, 19f, 67f)), 1e-6)
        assertNull(turn(2f, 2f, 2f, 2f, 4f, 4f))
        assertNull(turn(0f, 0f, 40f, 0f, 100f, 4f))
        assertNull(turn(0f, 0f, 40f, 0f, Float.NaN, 10f))
    }

    @Test fun exposureCurveIsBoundedAndUnavailableFramesDoNotCountAsAbsence() {
        val quality = DoorWatchFaceQuality
        assertNull(quality.toneCurve(120.0))
        assertNull(quality.toneCurve(0.0))
        assertFalse(quality.hasDetail(0.0, 0.0))
        assertFalse(quality.hasDetail(8.0, 0.1))
        assertTrue(quality.hasDetail(8.0, 4.0))
        assertTrue((requireNotNull(quality.toneCurve(8.0))[8].toInt() and 255) > 12)
        assertFalse(quality.usableCrop(30.0, 1.0))
        assertFalse(quality.usableCrop(8.0, 7.0))
        assertTrue(quality.usableCrop(30.0, 12.0))
        val curve = requireNotNull(quality.toneCurve(30.0)).map { it.toInt() and 255 }
        assertEquals(0, curve.first())
        assertEquals(255, curve.last())
        assertTrue(curve[30] > 30)
        assertTrue(curve.zipWithNext().all { (x, y) -> x <= y })
    }

    @Test fun anotherPersonBehindTheOwnerCannotTriggerAnAbsence() {
        val profile = DoorWatchFaceProfile.decode(front.encode())
        for (count in 2..3) {
            assertNull(FaceRead.scene(count, 24.0, false)!!.matches(profile))
        }
    }
}
