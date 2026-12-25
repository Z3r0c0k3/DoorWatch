package dev.frontconsole.launcher

import android.content.*
import android.graphics.SurfaceTexture
import android.os.*
import android.view.Surface
import android.view.TextureView

internal const val UPDATE = 1
internal const val READY = 2
internal const val FAILED = 3
internal const val RELEASE = 4

internal class FigureView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    var report: (FigureModel, Boolean) -> Unit = { _, _ -> }
    private var model: FigureModel? = null
    private var pose = Daypart.MORNING
    private var active = false
    private var reaction: Reaction? = null
    private var orbit: Orbit? = null
    private var connection: Connection? = null
    private var generation = 0

    fun bind(selection: FigureModel, daypart: Daypart, playing: Boolean,
             motion: Reaction?, camera: Orbit?) {
        if (selection == model && pose == daypart && active == playing &&
            reaction == motion && orbit == camera) return
        if (model != selection) generation++
        model = selection
        pose = daypart
        active = playing
        reaction = motion
        orbit = camera
        connection?.update()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        connection = Connection(texture).also { it.start() }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        connection?.update()
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val current = connection ?: return true
        connection = null
        current.stop()
        return false
    }

    // One connection per native window. Keep the texture alive until the renderer
    // acknowledges destruction, even if a new texture is already attached.
    private inner class Connection(private val texture: SurfaceTexture) : ServiceConnection {
        private val app = context.applicationContext
        private val main = Handler(Looper.getMainLooper())
        private var bound = false
        private var stopping = false
        private var sent = false
        private var lastDisconnect = 0L
        private var service: Messenger? = null
        private val release = Runnable {
            disconnect()
            texture.release()
        }
        private val client = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == RELEASE) {
                main.removeCallbacks(release)
                release.run()
            } else if (!stopping && generation == message.arg1) {
                model?.let { report(it, message.what == READY) }
            }
            true
        })

        fun start() {
            bound = app.bindService(Intent(app, FigureService::class.java), this, Context.BIND_AUTO_CREATE)
            if (!bound) failed()
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (!bound || stopping) return
            service = Messenger(binder)
            update()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            // Removing a task can kill the renderer while Android retains HOME.
            // Keep the binding so the system can reconnect. Send the surface to
            // the new process once, and avoid looping on broken native assets.
            service = null
            sent = false
            val now = SystemClock.elapsedRealtime()
            if (stopping || (lastDisconnect != 0L && now - lastDisconnect < 60_000L)) {
                failed()
                return
            }
            lastDisconnect = now
            generation++
        }
        override fun onBindingDied(name: ComponentName) = failed()

        private fun failed() {
            disconnect()
            if (!stopping) model?.let { report(it, false) }
        }

        private fun disconnect() {
            if (bound) app.unbindService(this)
            bound = false
            service = null
        }

        fun update() {
            val selection = model ?: return
            val endpoint = service ?: return
            val window = if (sent) null else Surface(texture)
            try {
                endpoint.send(Message.obtain(null, UPDATE, generation, 0).apply {
                    replyTo = client
                    data = Bundle().apply {
                        window?.let { putParcelable("window", it) }
                        putInt("width", width)
                        putInt("height", height)
                        putInt("kind", selection.kind.ordinal)
                        putBoolean("fullBody", selection.fullBody)
                        putInt("pose", pose.ordinal)
                        putInt("motion", reaction?.ordinal ?: -1)
                        orbit?.let {
                            putFloat("yaw", it.yaw)
                            putFloat("pitch", it.pitch)
                            putFloat("zoom", it.zoom)
                            putBoolean("spinning", it.spinning)
                            putInt("reset", it.reset)
                        }
                        putString("file", selection.customId)
                        putString("draft", selection.draft)
                        putBoolean("active", active)
                    }
                })
                sent = true
            } catch (_: RemoteException) {
                failed()
            } finally {
                window?.release()
            }
        }

        fun stop() {
            stopping = true
            val endpoint = service
            if (!sent || endpoint == null) return release.run()
            try {
                endpoint.send(Message.obtain(null, RELEASE).apply { replyTo = client })
                main.postDelayed(release, 3000L)
            } catch (_: RemoteException) {
                release.run()
            }
        }
    }
}
