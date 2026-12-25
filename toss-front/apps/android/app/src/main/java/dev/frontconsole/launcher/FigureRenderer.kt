package dev.frontconsole.launcher

import android.content.Context
import android.app.Service
import android.content.Intent
import android.opengl.Matrix
import android.os.*
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import com.google.android.filament.*
import com.google.android.filament.gltfio.*
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.sin

// All Filament calls, including creation and teardown, run on the same looper.
// Home and its preview share the engine, shader provider and loader.
private object Studio {
    val queue = Handler(HandlerThread("Figure").apply { start() }.looper)
    private var resources: Resources? = null
    private var users = 0
    private val cleanup = Runnable {
        resources?.close()
        resources = null
    }

    class Resources {
        init { Gltfio.init() }
        // The emulator's GLES translator cannot compile some Filament blit shaders.
        val engine = Engine.create(if (Build.HARDWARE == "ranchu") Engine.Backend.VULKAN else Engine.Backend.OPENGL)
        private val materials = UbershaderProvider(engine)
        val loader = AssetLoader(engine, materials, EntityManager.get())
        val data = ResourceLoader(engine, true)
        val ambient = IndirectLight.Builder().irradiance(1, floatArrayOf(.88f, .93f, 1f))
            .intensity(22_000f).build(engine)
        val key = EntityManager.get().create().also {
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .intensity(85_000f).direction(.45f, -.72f, -.62f)
                .color(1f, .96f, .92f).castShadows(false).build(engine, it)
        }

        fun close() {
            engine.destroyEntity(key)
            EntityManager.get().destroy(key)
            engine.destroyIndirectLight(ambient)
            data.destroy()
            loader.destroy()
            materials.destroyMaterials()
            materials.destroy()
            engine.destroy()
        }
    }

    fun acquire(): Resources {
        queue.removeCallbacks(cleanup)
        val current = resources ?: Resources().also { resources = it }
        users++
        return current
    }

    fun release() {
        if (--users == 0) queue.postDelayed(cleanup, 5000L)
    }
}

private class Stage(surface: Surface, private val studio: Studio.Resources) {
    private val engine = studio.engine
    private val chain = engine.createSwapChain(surface, SwapChainFlags.CONFIG_TRANSPARENT)
    private val renderer = engine.createRenderer().apply {
        clearOptions = Renderer.ClearOptions().apply {
            clear = true
            clearColor = floatArrayOf(0f, 0f, 0f, 0f)
        }
    }
    private val scene = engine.createScene().apply {
        addEntity(studio.key)
        indirectLight = studio.ambient
    }
    private val camera = engine.createCamera(EntityManager.get().create()).apply {
        setExposure(16f, 1f / 125f, 100f)
    }
    private val view = engine.createView().also {
        it.scene = scene
        it.camera = camera
        it.blendMode = View.BlendMode.TRANSLUCENT
        // MSAA smooths the silhouette without an extra FXAA pass on GLES.
        it.antiAliasing = View.AntiAliasing.NONE
        it.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply {
            enabled = true
            sampleCount = 4
        }
    }
    private var asset: FilamentAsset? = null
    private lateinit var animator: Animator
    private data class Playback(val index: Int, val duration: Float, val start: Long) {
        fun time(frame: Long) = if (duration > 0f) ((frame - start) / 1_000_000_000f) % duration else 0f
    }
    private var clipNames = emptyList<String>()
    private var current: Playback? = null
    private var previous: Playback? = null
    private var startTime = 0L
    private var part: Daypart? = null
    private var reaction: Reaction? = null
    private var orbit: Orbit? = null
    private var rotation = 0f
    private var lastFrame = 0L
    private var center = FloatArray(3)
    private var scale = 1f
    private var rigged = false
    private var fullBody = false
    private var fit = 1.05
    private val matrix = FloatArray(16)
    private var root = 0

    fun resize(width: Int, height: Int) {
        if (width < 1 || height < 1) return
        view.viewport = Viewport(0, 0, width, height)
        val ratio = width.toDouble() / height
        fit = max(1.05, 1.16 / ratio)
        frameCamera()
    }

    private fun updateOrbit(frame: Long, controls: Orbit?) {
        val elapsed = ((frame - lastFrame) * 1e-9f).coerceIn(0f, .08f)
        lastFrame = frame
        if (controls == orbit && controls?.spinning != true) return
        if (controls?.reset != orbit?.reset) rotation = 0f
        if (controls?.spinning == true) rotation = (rotation + 22f * elapsed) % 360f
        orbit = controls
        frameCamera()
    }

    private fun frameCamera() {
        val viewport = view.viewport
        val ratio = viewport.width.toDouble() / viewport.height.coerceAtLeast(1)
        // Frame the original LD rig in world coordinates. Its long tail puts
        // the face far off centre if the entire rest-pose box is fitted.
        val zoom = orbit?.zoom?.toDouble() ?: 1.0
        val angle = Math.toRadians(((orbit?.yaw ?: 0f) + rotation).toDouble())
        val pitch = orbit?.pitchRadians ?: 0.0
        val showcase = rigged && orbit != null
        val halfHeight = when {
            orbit != null -> requireNotNull(orbit).halfHeight(ratio, rigged)
            rigged -> fit * (if (fullBody) 33.5 else 16.7)
            else -> fit / zoom
        }
        val halfWidth = halfHeight * ratio
        val y = when {
            showcase -> 31.7 + (34.8 - halfHeight).coerceAtLeast(0.0)
            rigged -> if (fullBody) 31.7 else 48.55
            else -> 0.0
        }
        // For a full turn allow room for the long tail. As the user zooms in,
        // move the pivot towards the spine so the face remains in the frame.
        val z = if (showcase) -15.0 * (2.0 - zoom).coerceIn(0.0, 1.0) else 0.0
        val basis = CameraBasis(angle, pitch)
        camera.lookAt(90.0 * basis.x, y + 90.0 * basis.y, z + 90.0 * basis.z,
            0.0, y, z, basis.upX, basis.upY, basis.upZ)
        camera.setProjection(Camera.Projection.ORTHO, -halfWidth, halfWidth, -halfHeight, halfHeight, .1, 200.0)
    }

    fun load(context: Context, model: FigureModel) {
        fullBody = model.fullBody
        if (rigged && model.kind == Figure.ELLEN && asset != null && root != 0) {
            frameCamera()
            return
        }
        unload()
        val bytes = model.bytes(context)
        val glb = requireNotNull(studio.loader.createAsset(ByteBuffer.wrap(bytes)))
        asset = glb
        require(glb.resourceUris.isEmpty() && glb.renderableEntities.isNotEmpty())
        studio.data.loadResources(glb)
        animator = glb.instance.animator
        clipNames = List(animator.animationCount) { animator.getAnimationName(it).orEmpty() }
        glb.releaseSourceData()
        rigged = model.kind == Figure.ELLEN
        if (rigged) {
            for (entity in glb.renderableEntities) {
                val manager = engine.renderableManager
                manager.setCulling(manager.getInstance(entity), false)
            }
        } else if (model.kind == Figure.CUSTOM) {
            val bounds = glb.boundingBox
            center = bounds.center
            val extent = bounds.halfExtent.max()
            require(extent.isFinite() && extent > 0f && center.all(Float::isFinite))
            scale = .89f / extent
        } else {
            center.fill(0f)
            scale = 1f
        }
        root = engine.transformManager.getInstance(glb.root)
        frameCamera()
        scene.addEntities(glb.renderableEntities)
        part = null
        current = null
        previous = null
        rotation = 0f
        orbit = null
    }

    fun draw(frame: Long, pose: Daypart, motion: Reaction?, controls: Orbit?): Boolean {
        updateOrbit(frame, controls)
        if (pose != part || motion != reaction) {
            part = pose
            reaction = motion
            startTime = frame
            val index = chooseClip(clipNames, pose, motion)
            if (index >= 0 && current?.index != index) {
                previous = current
                current = Playback(index, animator.getAnimationDuration(index), frame)
            }
        }
        if (!renderer.beginFrame(chain, frame)) return false
        try {
            val t = (frame - startTime) / 1_000_000_000f
            current?.let { now ->
                animator.applyAnimation(now.index, now.time(frame))
                previous?.let { old ->
                    val mix = (frame - now.start) / 320_000_000f
                    if (mix < 1f) animator.applyCrossFade(old.index, old.time(frame), mix * mix * (3f - 2f * mix))
                    else previous = null
                }
                animator.updateBoneMatrices()
            }
            if (rigged) {
                renderer.render(view)
                return true
            }
            // A secondary, independent motion also brings static user models to life.
            val speed = when (pose) {
                Daypart.DAWN, Daypart.NIGHT -> 1.2f
                Daypart.EVENING -> 3.4f
                else -> 2.1f
            }
            val beat = sin(speed * t)
            val amount = if (animator.animationCount < 6) 1f else .22f
            val lean = when (pose) {
                Daypart.DAWN -> 12f + 6f * beat
                Daypart.MORNING -> -6f
                Daypart.LUNCH -> 5f + 5f * sin(4f * t)
                Daypart.AFTERNOON -> -10f + 4f * beat
                Daypart.EVENING -> 2f * beat
                Daypart.NIGHT -> 4f
            }
            val roll = when (pose) {
                Daypart.NIGHT -> 12f + 2f * beat
                Daypart.MORNING -> -6f + 3f * beat
                Daypart.EVENING -> 9f * beat
                else -> 2f * beat
            }
            Matrix.setIdentityM(matrix, 0)
            if (motion != null) {
                // Static and single-clip imports still get four visible responses.
                val p = (t / (REACTION_MS / 1000f)).coerceIn(0f, 1f) * Math.PI.toFloat()
                val weight = sin(p)
                when (motion) {
                    Reaction.HELLO -> Matrix.rotateM(matrix, 0, 15f * weight * sin(5f * p), 0f, 0f, 1f)
                    Reaction.CURIOUS -> Matrix.rotateM(matrix, 0, 26f * weight, 0f, 1f, .65f)
                    Reaction.SURPRISE -> {
                        Matrix.translateM(matrix, 0, 0f, .11f * weight, 0f)
                        Matrix.rotateM(matrix, 0, -19f * weight, 1f, 0f, 0f)
                    }
                    Reaction.CHEER -> Matrix.rotateM(matrix, 0, 18f * weight * sin(6f * p), 1f, 0f, 0f)
                }
            }
            Matrix.translateM(matrix, 0, 0f, .024f * beat * amount, 0f)
            Matrix.rotateM(matrix, 0, roll * amount, 0f, 0f, 1f)
            Matrix.rotateM(matrix, 0, lean * amount, 1f, 0f, 0f)
            Matrix.rotateM(matrix, 0, (5f + 8f * amount) * sin(t * .94f), 0f, 1f, 0f)
            Matrix.scaleM(matrix, 0, scale, scale * (1f + .009f * beat * amount), scale)
            Matrix.translateM(matrix, 0, -center[0], -center[1], -center[2])
            engine.transformManager.setTransform(root, matrix)
            renderer.render(view)
        } finally {
            renderer.endFrame()
        }
        return true
    }

    private fun unload() {
        root = 0
        rigged = false
        asset?.let {
            scene.removeEntities(it.renderableEntities)
            studio.loader.destroyAsset(it)
            studio.data.evictResourceData()
            asset = null
        }
    }

    fun close() {
        unload()
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        val cameraId = camera.entity
        engine.destroyCameraComponent(cameraId)
        EntityManager.get().destroy(cameraId)
        engine.destroySwapChain(chain)
        engine.flushAndWait()
        Studio.release()
    }
}

// Native shader or model failures must not take down the user's HOME process.
class FigureService : Service() {
    private val sessions = mutableMapOf<IBinder, Session>()
    private val endpoint by lazy {
        Messenger(Handler(Studio.queue.looper) { message ->
            val recipient = message.replyTo
            val id = recipient.binder
            if (message.what == RELEASE) {
                sessions.remove(id)?.close()
                recipient.answer(RELEASE)
            } else {
                val session = sessions.getOrPut(id) { Session(applicationContext, recipient) }
                session.update(message)
            }
            true
        })
    }

    override fun onBind(intent: Intent): IBinder = endpoint.binder

    override fun onDestroy() {
        Studio.queue.post {
            sessions.values.forEach { it.close() }
            sessions.clear()
        }
        super.onDestroy()
    }
}

private fun Messenger.answer(event: Int, generation: Int = 0) {
    try {
        send(Message.obtain(null, event, generation, 0))
    } catch (_: RemoteException) {
        // The client has gone away. onDestroy releases its remaining surfaces.
    }
}

private class Session(private val context: Context, private val recipient: Messenger) :
    Choreographer.FrameCallback {
    private val clock = Choreographer.getInstance()
    private var selected: FigureModel? = null
    private var generation = 0
    private var pose = Daypart.MORNING
    private var motion: Reaction? = null
    private var controls: Orbit? = null
    private var playing = false
    private var surface: Surface? = null
    private var stage: Stage? = null
    private var rendered = false
    private var failed = false
    private var width = 0
    private var height = 0

    @Suppress("DEPRECATION")
    fun update(message: Message) = safely {
        val args = message.data
        generation = message.arg1
        if (stage == null) {
            val window = requireNotNull(args.getParcelable<Surface>("window"))
            surface = window
            val studio = Studio.acquire()
            try {
                stage = Stage(window, studio)
            } catch (error: Throwable) {
                Studio.release()
                throw error
            }
        }
        val target = requireNotNull(stage)
        if (width != args.getInt("width") || height != args.getInt("height")) {
            width = args.getInt("width")
            height = args.getInt("height")
            target.resize(width, height)
        }
        pose = Daypart.entries[args.getInt("pose")]
        motion = Reaction.entries.getOrNull(args.getInt("motion", -1))
        controls = if (args.containsKey("yaw")) Orbit(args.getFloat("yaw"), args.getFloat("zoom"),
            args.getBoolean("spinning"), args.getInt("reset"), args.getFloat("pitch")) else null
        val model = FigureModel(Figure.entries[args.getInt("kind")], args.getString("file"),
            args.getString("draft"), args.getBoolean("fullBody"))
        if (model != selected) {
            selected = model
            rendered = false
            failed = false
            target.load(context, model)
        }
        val active = !failed && args.getBoolean("active")
        if (active != playing) {
            playing = active
            if (active) clock.postFrameCallback(this) else clock.removeFrameCallback(this)
        }
    }

    override fun doFrame(time: Long) = safely {
        if (stage?.draw(time, pose, motion, controls) == true && !rendered) {
            rendered = true
            recipient.answer(READY, generation)
        }
        clock.postFrameCallbackDelayed(this, 23)
    }

    private fun safely(action: () -> Unit) {
        try {
            action()
        } catch (error: Throwable) {
            if (error is VirtualMachineError) throw error
            Log.w("Figure", "Could not display figure", error)
            failed = true
            playing = false
            clock.removeFrameCallback(this)
            recipient.answer(FAILED, generation)
        }
    }

    fun close() {
        clock.removeFrameCallback(this)
        stage?.close()
        surface?.release()
    }
}
