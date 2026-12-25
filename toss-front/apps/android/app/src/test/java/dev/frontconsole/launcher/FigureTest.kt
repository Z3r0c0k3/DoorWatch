package dev.frontconsole.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FigureTest {
    @Test fun localHourSelectsTheExpectedGreeting() {
        val hours = listOf(6, 5, 3, 3, 3, 4)
        val expected = Daypart.entries.flatMapIndexed { i, pose -> List(hours[i]) { pose } }
        assertEquals(expected, (0..23).map(Daypart::at))
        assertEquals(6, Daypart.entries.map { it.line }.distinct().size)
        assertEquals("편안한 밤 보내세요", Daypart.at(20).line)
        assertEquals(Daypart.DAWN, Daypart.at(0))
        assertEquals(Figure.ELLEN, FigureModel().kind)
        assertEquals(6, Daypart.entries.map { it.greeting(Figure.ELLEN) }.distinct().size)
    }

    @Test fun packagedFiguresHaveOrderedDaypartsAndOnlyEllenHasTouchReactions() {
        val dayparts = Daypart.entries.map { it.name.lowercase() }
        val reactions = listOf("hello", "curious", "surprise", "cheer")
        for (kind in Figure.entries.filterNot { it == Figure.CUSTOM }) {
            val data = File("src/main/assets/figures/${kind.name.lowercase()}.glb").readBytes()
            val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x46546C67, buffer.int)
            assertEquals(2, buffer.int)
            assertEquals(data.size, buffer.int)
            val size = buffer.int
            assertEquals(0x4E4F534A, buffer.int)
            val doc = JSONObject(String(data, 20, size, Charsets.UTF_8))
            buffer.position(20 + size)
            assertEquals(data.size - size - 28, buffer.int)
            assertEquals(0x004E4942, buffer.int)
            val binary = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
            val resources = doc.getJSONArray("buffers")
            assertEquals(1, resources.length())
            assertFalse(resources.getJSONObject(0).has("uri"))
            val clips = doc.getJSONArray("animations")
            val expected = if (kind == Figure.ELLEN) dayparts + reactions else dayparts
            assertEquals(kind.name, expected, (0 until clips.length()).map { clips.getJSONObject(it).getString("name") })
            if (kind == Figure.ELLEN) {
                val skin = doc.getJSONArray("skins").getJSONObject(0)
                assertTrue(skin.getJSONArray("joints").length() in 1..256)
            }
            for ((index, name) in expected.withIndex()) {
                val clip = clips.getJSONObject(index)
                val channels = clip.getJSONArray("channels")
                val targets = (0 until channels.length()).map {
                    val target = channels.getJSONObject(it).getJSONObject("target")
                    target.getInt("node") to target.getString("path")
                }
                assertTrue("$kind/$name", targets.map { it.first }.distinct().size > 3)
                if (kind == Figure.ELLEN) {
                    // The supplied rig uses these nodes for the head, left/right hands, tail and blink.
                    for (node in listOf(13, 87, 141, 217)) {
                        assertTrue("$name missing rotation for node $node", (node to "rotation") in targets)
                    }
                    assertTrue("$name missing blink", (269 to "weights") in targets)
                    if (index >= dayparts.size) {
                        assertEquals("$name duration in seconds", 3.2f, duration(doc, binary, clip), 0.0001f)
                    }
                }
            }
        }
    }

    private fun duration(doc: JSONObject, binary: ByteBuffer, clip: JSONObject): Float {
        val channels = clip.getJSONArray("channels")
        val samplers = clip.getJSONArray("samplers")
        val timelines = (0 until channels.length()).map {
            samplers.getJSONObject(channels.getJSONObject(it).getInt("sampler")).getInt("input")
        }.distinct()
        return timelines.maxOf { input ->
            val accessor = doc.getJSONArray("accessors").getJSONObject(input)
            assertEquals("SCALAR", accessor.getString("type"))
            assertEquals(5126, accessor.getInt("componentType"))
            val view = doc.getJSONArray("bufferViews").getJSONObject(accessor.getInt("bufferView"))
            val start = view.optInt("byteOffset") + accessor.optInt("byteOffset")
            val last = start + (accessor.getInt("count") - 1) * view.optInt("byteStride", 4)
            binary.getFloat(last)
        }
    }
}
