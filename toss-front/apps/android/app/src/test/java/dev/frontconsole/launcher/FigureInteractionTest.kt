package dev.frontconsole.launcher

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class FigureInteractionTest {
    @Test fun touchRepliesDoNotRepeatEvenAfterTheGreetingReturns() {
        val random = Random(64)
        for (kind in listOf(Figure.ELLEN, Figure.CUSTOM)) {
            var old: Reply? = null
            val seen = mutableSetOf<Reaction>()
            repeat(200) {
                val reply = nextReply(kind, old?.motion, random)
                assertNotEquals(old?.motion, reply.motion)
                assertNotEquals(old?.line, reply.line)
                seen.add(reply.motion)
                old = reply
            }
            assertEquals(Reaction.entries.toSet(), seen)
        }
    }

    @Test fun clipLookupSupportsNamedCustomAndStaticAssets() {
        val names = Daypart.entries.map { it.name } + Reaction.entries.map { it.name.lowercase() }
        for (part in Daypart.entries) {
            assertEquals(part.ordinal, chooseClip(names, part, null))
            for (motion in Reaction.entries) {
                assertEquals(6 + motion.ordinal, chooseClip(names, part, motion))
                assertEquals(-1, chooseClip(emptyList(), part, motion))
                assertEquals(0, chooseClip(listOf("idle"), part, motion))
                val imported = listOf("idle", "walk", "dance")
                assertNotEquals(chooseClip(imported, part, null), chooseClip(imported, part, motion))
            }
        }
    }

    @Test fun manualDragStopsRotationAndFrontResetsTheView() {
        val moved = Orbit(spinning = true).drag(435f, 5f, 32f)
        assertFalse(moved.spinning)
        assertEquals(32f, moved.pitch)
        assertEquals(75f, moved.yaw)
        assertEquals(2.2f, moved.zoom)
        assertEquals(.8f, moved.drag(0f,.05f).zoom)
        assertEquals(Orbit(reset=1), moved.front())
    }

    @Test fun verticalDragReachesBothPolesAndClampsWithoutChangingYaw() {
        val start = Orbit(yaw = 75f, zoom = 1.6f)
        for (limit in listOf(-90f, 90f)) {
            val pole = start.drag(0f, 1f, limit)
            assertEquals(start.copy(pitch = limit), pole)
            assertEquals(pole, start.drag(0f, 1f, limit * 2))
            assertEquals(pole, pole.drag(0f, 1f, limit))
            assertEquals(pole.copy(yaw = 105f), pole.drag(30f, 1f))
            assertEquals(start, pole.drag(0f, 1f, -limit))
            assertEquals(Orbit(reset = 1), pole.front())
        }
    }

    @Test fun cameraUpStaysPerpendicularThroughBothPolesAndAFullTurn() {
        for (yaw in -360..360 step 15) {
            for (pitch in listOf(-90.0, -89.999, -45.0, 0.0, 45.0, 89.999, 90.0)) {
                with(CameraBasis(Math.toRadians(yaw.toDouble()), Math.toRadians(pitch))) {
                    assertEquals(1.0, x*x + y*y + z*z, 1e-12)
                    assertEquals(1.0, upX*upX + upY*upY + upZ*upZ, 1e-12)
                    assertEquals(0.0, x*upX + y*upY + z*upZ, 1e-12)
                    if (pitch == 90.0 || pitch == -90.0) assertEquals(pitch / 90.0, y, 1e-12)
                }
            }
        }
    }

    @Test fun projectionHeightStaysPositiveAndFiniteAtBothPoles() {
        for (pitch in listOf(-90f, 90f)) {
            for (zoom in listOf(.8f, 1f, 2.2f)) {
                val orbit = Orbit(pitch = pitch, zoom = zoom)
                for (aspect in listOf(9.0 / 16, 1.0, 16.0 / 9)) {
                    for (ellen in listOf(true, false)) {
                        val height = orbit.halfHeight(aspect, ellen)
                        assertTrue("pitch=$pitch zoom=$zoom aspect=$aspect ellen=$ellen height=$height",
                            height.isFinite() && height > 0.0)
                    }
                }
            }
        }
    }
}
