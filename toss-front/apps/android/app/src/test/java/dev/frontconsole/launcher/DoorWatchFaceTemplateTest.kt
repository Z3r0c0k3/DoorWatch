package dev.frontconsole.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DoorWatchFaceTemplateTest {
    private fun sample(x: Float, y: Float) = DoorWatchFaceTemplate.from(
        FloatArray(DoorWatchFaceTemplate.DIMENSIONS).also { it[0] = x; it[1] = y }
    )
    private val owner = sample(2f, 1f)
    private val other = sample(-1f, 2f)

    @Test fun roundTripPreservesCosine() {
        val restored = DoorWatchFaceTemplate.decode(owner.encode())
        assertTrue(restored.matches(sample(1.5f, 0.8f)))
        assertFalse(restored.matches(other))
    }

    @Test fun enrollmentRequiresConsecutiveConsistentSamples() {
        val session = DoorWatchFaceTemplate.Enrollment()
        repeat(4) { assertNull(session.add(owner)) }
        assertNull(session.add(other))
        assertEquals(0, session.count)
        repeat(4) { assertNull(session.add(owner)) }
        assertNull(session.add(null))
        repeat(4) { assertNull(session.add(owner)) }
        val registered = requireNotNull(session.add(sample(4f, 2.2f)))
        assertTrue(registered.matches(owner))
        assertFalse(registered.matches(other))
    }

    @Test fun invalidDescriptorsDoNotMatch() {
        assertTrue(runCatching { sample(0f, 0f) }.isFailure)
        assertTrue(runCatching { sample(Float.NaN, 1f) }.isFailure)
        assertTrue(runCatching { DoorWatchFaceTemplate.decode("invalid") }.isFailure)
    }
}
