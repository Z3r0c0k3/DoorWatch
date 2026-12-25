package dev.frontconsole.launcher

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FigureVoiceTest {
    @Test fun eachTouchHasOneShortVorbisClip() {
        val directory = File("src/main/assets/voices/ellen")
        val lines = Reaction.entries.flatMap { it.ellen }
        val ids = lines.map { requireNotNull(ellenVoiceId(it)) }
        assertEquals(12, ids.distinct().size)
        assertEquals(ids.map { "$it.ogg" }.toSet(), directory.list().orEmpty().toSet())
        for (id in ids) {
            val audio = File(directory, "$id.ogg").readBytes()
            val buffer = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
            var page = 0
            var frames = 0L
            // In the first packet, the Vorbis identification header contains
            // the sample rate. Each final Ogg granule counts decoded samples.
            val firstPacket = 27 + (audio[26].toInt() and 255)
            assertEquals("vorbis", String(audio, firstPacket + 1, 6, Charsets.US_ASCII))
            val rate = buffer.getInt(firstPacket + 12)
            assertEquals(44100, rate)
            while (page < audio.size) {
                assertEquals("OggS", String(audio, page, 4, Charsets.US_ASCII))
                frames = buffer.getLong(page + 6)
                val segments = audio[page + 26].toInt() and 255
                val body = (0 until segments).sumOf { audio[page + 27 + it].toInt() and 255 }
                page += 27 + segments + body
            }
            assertEquals(audio.size, page)
            assertTrue(id, frames * 1000 / rate in 300L..REACTION_MS)
        }
    }

    @Test fun greetingsAndOtherCharactersHaveNoVoice() {
        Daypart.entries.forEach { assertNull(ellenVoiceId(it.greeting(Figure.ELLEN))) }
        Reaction.entries.flatMap { it.other }.forEach { assertNull(ellenVoiceId(it)) }
        Figure.entries.filterNot { it == Figure.ELLEN }.forEach { kind ->
            val conversation = FigureConversation(kind) { error("Unexpected voice callback") }
            conversation.touch()
            assertNotNull(conversation.reply)
        }
    }

    @Test fun onlyTouchStartsTheSelectedLineAndACustomCaptionKeepsTheMotion() {
        val spoken = mutableListOf<String>()
        val conversation = FigureConversation(Figure.ELLEN) { line ->
            spoken.add(line)
            "변경한 대사"
        }
        assertTrue(spoken.isEmpty())
        repeat(20) { i ->
            conversation.touch()
            val reply = requireNotNull(conversation.reply)
            assertEquals("변경한 대사", reply.line)
            assertTrue(spoken.last() in reply.motion.ellen)
            assertNotNull(ellenVoiceId(spoken.last()))
            conversation.finish()
            assertNull(conversation.reply)
            assertEquals(i + 1, spoken.size)
        }
    }
}
