package dev.frontconsole.launcher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

// Only interaction lines have clips. Neither a greeting nor a pose can start audio.
private val ellenVoices = buildMap {
    for (motion in Reaction.entries) motion.ellen.forEachIndexed { index, line ->
        put(line, "${motion.name.lowercase()}_${index + 1}")
    }
}

internal fun ellenVoiceId(line: String): String? = ellenVoices[line]
internal val LocalFigureVoice = staticCompositionLocalOf<FigureVoicePlayer> { error("No voice player") }
internal val LocalVoiceEnabled = compositionLocalOf { false }

@Composable
internal fun ProvideFigureVoice(enabled: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val voice = remember(context) { FigureVoicePlayer(context) }
    DisposableEffect(owner, voice) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) voice.stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            voice.stop()
        }
    }
    CompositionLocalProvider(LocalFigureVoice provides voice, LocalVoiceEnabled provides enabled, content = content)
}

// A single player belongs to the launcher, never to the GL renderer. Every
// callback checks ownership so a delayed prepare cannot replay a previous tap.
internal class FigureVoicePlayer(private val context: Context) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private var current: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private val timeout = Runnable { stop() }

    fun play(line: String) {
        stop()
        val id = ellenVoiceId(line) ?: return
        playClip(id, custom = figureVoiceOverride(context, id).isFile)
    }

    private fun playClip(id: String, custom: Boolean) {
        val player = runCatching { MediaPlayer() }.getOrNull() ?: return
        current = player
        fun failed() {
            if (current !== player) return
            stop()
            if (custom) playClip(id, custom = false)
        }
        try {
            player.setAudioAttributes(attributes)
            player.setOnErrorListener { _, _, _ -> failed(); true }
            player.setOnCompletionListener { if (current === it) stop() }
            player.setOnPreparedListener { ready ->
                if (current !== ready) return@setOnPreparedListener
                try {
                    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attributes)
                        .setOnAudioFocusChangeListener({ change ->
                            if (change < 0 && current === ready) stop()
                        }, handler)
                        .build()
                    if (manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                        focus = request
                        ready.start()
                    } else stop()
                } catch (_: RuntimeException) {
                    stop()
                }
            }
            if (custom) {
                figureVoiceOverride(context, id).inputStream().use { player.setDataSource(it.fd) }
            } else {
                context.assets.openFd("voices/ellen/$id.ogg").use { player.setDataSource(it) }
            }
            handler.postDelayed(timeout, REACTION_MS)
            player.prepareAsync()
        } catch (_: Exception) {
            failed()
        }
    }

    fun stop() {
        handler.removeCallbacks(timeout)
        val old = current
        current = null
        old?.release()
        focus?.let { manager.abandonAudioFocusRequest(it) }
        focus = null
    }
}
