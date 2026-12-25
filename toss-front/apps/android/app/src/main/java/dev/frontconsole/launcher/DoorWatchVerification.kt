package dev.frontconsole.launcher

import kotlin.math.abs

/** One foreground-only management challenge. This gesture is not liveness detection. */
internal class DoorWatchVerification(private val startedAt: Long) {
    companion object {
        const val TIMEOUT_MS = 12_000L
        private const val MAX_GAP_MS = 1_600L
        private const val MIN_STEP_MS = 200L
    }

    private enum class Step { CENTER, TURN, RETURN, COMPLETE }

    private var step = Step.CENTER
    private var lastAt: Long? = null
    private var previous: Double? = null
    private var center = 0.0
    val passed get() = step == Step.COMPLETE
    val prompt get() = when (step) {
        Step.CENTER -> "1/3 · 카메라 정면을 바라봐 주세요."
        Step.TURN -> "2/3 · 고개를 한쪽으로 살짝 돌려 잠시 유지해 주세요."
        Step.RETURN -> "3/3 · 다시 정면을 바라봐 주세요."
        Step.COMPLETE -> "본인 확인 완료"
    }

    private fun reset() {
        step = Step.CENTER
        previous = null
        center = 0.0
    }

    // Timestamps are monotonic capture times. Each pose needs two different
    // frames of the registered person, never the last result of auto mode.
    fun sample(present: Boolean?, turn: Double, now: Long) {
        if (passed) return
        val elapsed = now - startedAt
        val delta = lastAt?.let { now - it }
        if (elapsed !in 0L until TIMEOUT_MS || present != true || turn !in -0.48..0.48 ||
            (delta != null && (delta <= 0 || delta > MAX_GAP_MS))) {
            reset()
            if (delta == null || delta > 0) lastAt = now
            return
        }
        if (delta != null && delta < MIN_STEP_MS) return
        lastAt = now
        val prior = previous
        previous = null
        when (step) {
            Step.CENTER -> if (abs(turn) <= 0.15) {
                if (prior == null || abs(turn - prior) > 0.06) previous = turn
                else {
                    center = (turn + prior) / 2
                    step = Step.TURN
                }
            }
            Step.TURN -> if (abs(turn - center) >= 0.10) {
                // Either side works, including on devices with mirrored sensors.
                if (prior == null || (turn - center) * (prior - center) < 0) previous = turn
                else step = Step.RETURN
            }
            Step.RETURN -> if (abs(turn) <= 0.15 && abs(turn - center) <= 0.06) {
                if (prior == null) previous = turn else step = Step.COMPLETE
            }
            Step.COMPLETE -> Unit
        }
    }
}
