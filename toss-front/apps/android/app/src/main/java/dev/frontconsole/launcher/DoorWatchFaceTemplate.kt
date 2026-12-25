package dev.frontconsole.launcher

import java.nio.ByteBuffer
import java.util.Base64
import kotlin.math.sqrt

/** One L2-normalized SFace descriptor. Never put a descriptor in UI or network state. */
internal class DoorWatchFaceTemplate private constructor(private val vector: FloatArray) {
    fun matches(other: DoorWatchFaceTemplate): Boolean {
        var cosine = 0f
        for (i in vector.indices) cosine += vector[i] * other.vector[i]
        return cosine >= 0.50f
    }

    fun encode(): String {
        val buffer = ByteBuffer.allocate(DIMENSIONS * Float.SIZE_BYTES)
        buffer.asFloatBuffer().put(vector)
        return PREFIX + Base64.getEncoder().encodeToString(buffer.array())
    }

    companion object {
        const val DIMENSIONS = 128
        private const val PREFIX = "sface-2021dec-v1:"

        fun from(raw: FloatArray): DoorWatchFaceTemplate {
            require(raw.size == DIMENSIONS)
            val norm = sqrt(raw.sumOf { it.toDouble() * it })
            require(norm > 0 && norm.isFinite())
            return DoorWatchFaceTemplate(FloatArray(DIMENSIONS) { (raw[it] / norm).toFloat() })
        }

        fun decode(encoded: String): DoorWatchFaceTemplate {
            require(encoded.startsWith(PREFIX))
            val bytes = Base64.getDecoder().decode(encoded.removePrefix(PREFIX))
            require(bytes.size == DIMENSIONS * Float.SIZE_BYTES)
            val raw = FloatArray(DIMENSIONS)
            ByteBuffer.wrap(bytes).asFloatBuffer().get(raw)
            return from(raw)
        }
    }

    class Enrollment(private val required: Int = REQUIRED) {
        private val samples = mutableListOf<DoorWatchFaceTemplate>()
        val count get() = samples.size

        fun add(sample: DoorWatchFaceTemplate?): DoorWatchFaceTemplate? {
            if (sample == null || samples.any { !it.matches(sample) }) {
                samples.clear()
                return null
            }
            samples += sample
            if (count < required) return null
            val sum = FloatArray(DIMENSIONS)
            for (item in samples) for (i in sum.indices) sum[i] += item.vector[i]
            samples.clear()
            return from(sum)
        }

        companion object {
            const val REQUIRED = 5
        }
    }
}
