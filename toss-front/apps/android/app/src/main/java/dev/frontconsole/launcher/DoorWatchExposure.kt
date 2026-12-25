package dev.frontconsole.launcher

import androidx.camera.core.Camera
import java.util.concurrent.Future

/** Main-thread owner of exposure compensation for one bound face analysis session. */
internal class DoorWatchExposure(private val camera: Camera) {
    private var policy = try {
        val state = camera.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) null else DoorWatchExposurePolicy(
            state.exposureCompensationIndex,
            state.exposureCompensationRange.upper,
            state.exposureCompensationStep.toDouble()
        )
    } catch (_: Exception) {
        null
    }
    private var pending: Future<Int>? = null
    private var requestedAt = 0L
    private var needsRestore = false

    fun observe(luma: Double, now: Long) {
        val active = policy ?: return
        try {
            // Never wait for CameraX on the UI thread or stack competing requests.
            pending?.let {
                if (!it.isDone) {
                    if (now - requestedAt >= 5_000L) close()
                    return
                }
                check(it.get() == active.target)
                needsRestore = active.target != active.original
                pending = null
            }
            val target = active.observe(luma, now) ?: return
            requestedAt = now
            needsRestore = true
            pending = camera.cameraControl.setExposureCompensationIndex(target)
        } catch (_: Exception) {
            // A device can report support and still reject the request. Keep analyzing.
            close()
        }
    }

    fun close() {
        val active = policy ?: return
        policy = null
        if (!needsRestore) return
        pending = null
        try {
            camera.cameraControl.setExposureCompensationIndex(active.original)
        } catch (_: Exception) {
            // The camera may already have closed during a lifecycle transition.
        }
    }
}

/** Indices are device-specific. Limit both the added exposure and the final boost to +1 EV. */
internal class DoorWatchExposurePolicy(val original: Int, upper: Int, stepEv: Double) {
    private val ceiling = if (stepEv > 0.0 && stepEv.isFinite()) {
        val oneEv = (1.0 / stepEv).toInt()
        minOf(upper, minOf(original, 0) + oneEv)
    } else original
    var target = original
        private set
    private var lastFrame = -1L
    private var settleUntil = 0L
    private var streak = 0

    fun observe(luma: Double, now: Long): Int? {
        if (ceiling <= original || now <= lastFrame) return null
        if (now - lastFrame > 2_000L) streak = 0
        lastFrame = now
        if (now < settleUntil) return null

        // Leave a wide dead band so the extra light itself won't trigger a reset.
        streak = when {
            luma in 0.0..40.0 && target < ceiling -> maxOf(0, streak) + 1
            luma in 90.0..255.0 && target > original -> minOf(0, streak) - 1
            else -> 0
        }
        target = when (streak) {
            3 -> target + 1
            -3 -> original
            else -> return null
        }
        streak = 0
        settleUntil = now + 2_000L
        return target
    }
}
