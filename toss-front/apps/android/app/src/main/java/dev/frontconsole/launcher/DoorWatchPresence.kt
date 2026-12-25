package dev.frontconsole.launcher

internal class FaceRead(
    val message: String,
    val face: DoorWatchFaceTemplate? = null,
    val turn: Double = 0.0,
    val unavailable: Boolean = false
) {
    fun matches(profile: DoorWatchFaceProfile): Boolean? =
        if (unavailable) null else face?.let { profile.matches(it, turn) } == true

    companion object {
        // A healthy live frame without a match is a miss even after dark.
        // A second person behind the owner must never start the absence timer.
        fun scene(count: Int, light: Double, enrolling: Boolean): FaceRead? = when (count) {
            1 -> null // proceed to alignment and matching
            0 -> FaceRead(when {
                light < 35 -> "주변이 어두워 얼굴을 찾지 못했습니다."
                light > 225 -> "빛이 너무 강해 얼굴을 찾지 못했습니다."
                enrolling -> "카메라 정면을 바라봐 주세요."
                else -> "카메라에 얼굴이 보이지 않습니다."
            })
            else -> FaceRead("여러 얼굴 감지 · 한 분만 카메라 앞에 서 주세요.", unavailable = true)
        }
    }
}

/** Only the server may change the armed state. These timers drive polling and
 * the widget, including when the details dialog is closed. Times are monotonic. */
internal class DoorWatchPresence {
    companion object {
        const val POLL_MS = 900L
        private const val ABSENCE_MS = 5_000L
        private const val EXPIRES_MS = 2_000L
        private const val SERVER_TIMEOUT_MS = 3_500L
    }

    private var match: Boolean? = null
    private var sampledAt = 0L
    private var absenceStart: Long? = null
    private var previousReply: Long? = null

    fun reset() {
        match = null
        absenceStart = null
        previousReply = null
    }

    fun current(now: Long) = match.takeIf { now - sampledAt in 0L..EXPIRES_MS }

    fun sample(value: Boolean?, capturedAt: Long, now: Long): Boolean {
        val previous = current(now)
        match = value.takeIf { now - capturedAt in 0L..EXPIRES_MS }
        sampledAt = capturedAt
        return previous != match
    }

    // Start the countdown only after the server has acknowledged a miss.
    // Do not send a manual disarm command: that would disable future auto arming.
    fun acknowledge(counting: Boolean, now: Long): Int? {
        val interrupted = previousReply?.let { now - it > SERVER_TIMEOUT_MS } ?: true
        previousReply = now
        if (!counting) {
            absenceStart = null
            return null
        }
        if (absenceStart == null || interrupted) absenceStart = now
        val left = remaining(now) ?: return null
        return ((left + 999) / 1_000).toInt()
    }

    private fun remaining(now: Long) = absenceStart?.let { (it + ABSENCE_MS - now).coerceAtLeast(0L) }

    fun nextPoll(now: Long): Long {
        val left = remaining(now) ?: return POLL_MS
        // Aim just beyond the five-second mark to allow for transport jitter.
        return if (left == 0L) 350L else minOf(POLL_MS, left + 25L)
    }
}
