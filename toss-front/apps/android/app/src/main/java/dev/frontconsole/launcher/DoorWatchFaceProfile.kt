package dev.frontconsole.launcher

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pure image quality decisions, shared by enrollment and verification. */
internal object DoorWatchFaceQuality {
    // Preserve highlights and true black. Limit amplification in severe underexposure.
    fun toneCurve(luma: Double): ByteArray? {
        if (!luma.isFinite() || luma < 5.0 || luma >= 95.0) return null
        val gamma = (ln(95.0 / 255.0) / ln(luma / 255.0)).coerceIn(0.55, 1.0)
        return ByteArray(256) { (255.0 * (it / 255.0).pow(gamma)).roundToInt().toByte() }
    }

    fun sceneUsable(luma: Double) = luma in 5.0..250.0
    fun canConfirmEmpty(luma: Double, faces: Int) = faces == 0 && luma in 35.0..225.0
    fun usableCrop(luma: Double, contrast: Double) = luma in 12.0..240.0 && contrast >= 5.0

    // YuNet columns 4..9 hold the eyes and nose. Project onto the eye line so
    // distance, scale and a slight head tilt do not change the turn measurement.
    fun turn(points: FloatArray): Double? {
        if (points.size < 10) return null
        val dx = (points[6] - points[4]).toDouble()
        val dy = (points[7] - points[5]).toDouble()
        val distanceSquared = dx * dx + dy * dy
        if (distanceSquared < 12.0 * 12.0) return null
        val nx = points[8] - (points[4] + points[6]) / 2.0
        val ny = points[9] - (points[5] + points[7]) / 2.0
        val offset = (nx * dx + ny * dy) / distanceSquared
        return offset.takeIf { it in -0.48..0.48 }
    }
}

/** Select one pose before matching. Never learn from an unattended camera. */
internal class DoorWatchFaceProfile private constructor(private val views: List<View>) {
    private class View(val turn: Double, val face: DoorWatchFaceTemplate)

    fun matches(face: DoorWatchFaceTemplate, turn: Double): Boolean =
        views.minBy { abs(it.turn - turn) }.face.matches(face)

    fun encode(): String = if (views.size == 1) views.first().face.encode() else
        PREFIX + views.joinToString("|") { "${it.turn},${it.face.encode()}" }

    companion object {
        private const val PREFIX = "sface-2021dec-v2:"
        private const val MIN_TURN = 0.10
        private const val SIDE_SAMPLES = 3

        fun decode(encoded: String): DoorWatchFaceProfile {
            if (!encoded.startsWith(PREFIX)) {
                // Keep using the existing encrypted v1 descriptor until the owner re-enrolls.
                return DoorWatchFaceProfile(listOf(View(0.0, DoorWatchFaceTemplate.decode(encoded))))
            }
            val views = encoded.removePrefix(PREFIX).split('|').map { item ->
                val turn = item.substringBefore(',').toDouble()
                require(turn in -0.48..0.48)
                View(turn, DoorWatchFaceTemplate.decode(item.substringAfter(',')))
            }
            require(views.size == 3 && views[1].turn < views[0].turn && views[2].turn > views[0].turn)
            return DoorWatchFaceProfile(views)
        }
    }

    class Enrollment {
        private val captured = mutableListOf<View>()
        private var series = DoorWatchFaceTemplate.Enrollment()
        private var totalTurn = 0.0
        private var direction = 0
        private val required get() = if (captured.isEmpty()) DoorWatchFaceTemplate.Enrollment.REQUIRED else SIDE_SAMPLES
        private val instruction get() = when (captured.size) {
            0 -> "카메라 정면을 바라봐 주세요."
            1 -> "얼굴을 한쪽으로 살짝 돌려 주세요."
            else -> "이번에는 반대쪽으로 살짝 돌려 주세요."
        }
        var message = instruction
            private set

        // Interrupted frames invalidate only the unfinished set. Every side
        // view must still match the same completed frontal reference.
        fun interrupt(reason: String = instruction) {
            totalTurn = 0.0
            series.add(null)
            message = reason
        }

        fun add(face: DoorWatchFaceTemplate, turn: Double): DoorWatchFaceProfile? {
            val offset = turn - (captured.firstOrNull()?.turn ?: 0.0)
            val side = if (offset < 0) -1 else 1
            val valid = when (captured.size) {
                0 -> abs(turn) <= 0.15
                1 -> abs(offset) >= MIN_TURN && (series.count == 0 || side == direction)
                else -> offset * direction <= -MIN_TURN
            }
            if (!valid || turn !in -0.48..0.48) {
                interrupt()
                return null
            }
            if (captured.isNotEmpty() && !captured.first().face.matches(face)) {
                interrupt("정면과 같은 얼굴로 각도를 조금 줄여 주세요.")
                return null
            }
            if (captured.size == 1) direction = side
            totalTurn += turn
            val average = series.add(face)
            if (average == null) {
                if (series.count == 0) interrupt("같은 얼굴로 다시 시도해 주세요.")
                else message = "이 각도를 유지해 주세요. ${captured.size + 1}/3단계 · ${series.count}/$required"
                return null
            }
            captured += View(totalTurn / required, average)
            if (captured.size == 3) {
                return DoorWatchFaceProfile(listOf(captured.first()) + captured.drop(1).sortedBy { it.turn })
            }
            series = DoorWatchFaceTemplate.Enrollment(SIDE_SAMPLES)
            interrupt()
            return null
        }
    }
}
