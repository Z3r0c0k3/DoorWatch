package dev.frontconsole.launcher

import android.content.Context
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF
import java.io.File

internal object DoorWatchFaceStore {
    private fun secret(context: Context) =
        DeviceSecret(context, "doorwatch-face.bin", "front.doorwatch.face.v1")

    fun registered(context: Context) = secret(context).exists
    fun delete(context: Context) = runCatching { secret(context).clear() }.isSuccess

    fun load(context: Context) = DoorWatchFaceTemplate.decode(checkNotNull(secret(context).read()))
    fun save(context: Context, template: DoorWatchFaceTemplate) = secret(context).save(template.encode())
}

@Composable
internal fun DoorWatchFaceCapture(
    enabled: Boolean,
    enrolling: Boolean,
    onSample: (Boolean?, String) -> Unit,
    onEnrolled: () -> Unit
) {
    if (!enabled) return
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val sample by rememberUpdatedState(onSample)
    val enrolled by rememberUpdatedState(onEnrolled)
    LaunchedEffect(owner, enrolling) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            sample(null, "카메라 준비 중")
            try {
                captureFaces(context, owner, enrolling, { present, message -> sample(present, message) })
                if (enrolling) enrolled()
            } catch (e: CancellationException) {
                sample(null, "얼굴 인식 일시 중지")
                throw e
            } catch (_: LinkageError) {
                sample(null, "이 기기에서 얼굴 인식 엔진을 실행할 수 없습니다.")
            } catch (_: Exception) {
                sample(null, "카메라와 등록 정보를 확인하고 다시 시도해 주세요.")
            }
        }
    }
}

// Reuse the two native networks across lifecycle changes. They must not run concurrently.
private val faceWorker = Dispatchers.Default.limitedParallelism(1)
private var networks: FaceNetworks? = null

private suspend fun captureFaces(
    context: Context,
    owner: LifecycleOwner,
    enrolling: Boolean,
    sample: (Boolean?, String) -> Unit
) {
    val profile = if (enrolling) null else withContext(Dispatchers.IO) { DoorWatchFaceStore.load(context) }
    val enrollment = DoorWatchFaceTemplate.Enrollment()
    val engine = withContext(faceWorker) {
        networks ?: FaceNetworks(context).also { networks = it }
    }
    val provider = ProcessCameraProvider.awaitInstance(context)
    val cameras = provider.availableCameraInfos
    // Some kiosks expose their only built-in lens as back-facing or external.
    val lens = cameras.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_FRONT } ?: cameras.first()
    val resolution = ResolutionStrategy(android.util.Size(640, 480),
        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
    val analysis = ImageAnalysis.Builder()
        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(resolution).build())
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
    val results = Channel<FaceRead>(Channel.CONFLATED)
    var nextFrame = 0L
    try {
        analysis.setAnalyzer(faceWorker.asExecutor()) { image ->
            try {
                val now = SystemClock.elapsedRealtime()
                if (now >= nextFrame) {
                    nextFrame = now + 400
                    val reading = try {
                        engine.read(image, enrolling)
                    } catch (_: Exception) {
                        FaceRead("영상 분석 오류", unavailable = true)
                    }
                    results.trySend(reading)
                }
            } finally {
                image.close()
            }
        }
        provider.bindToLifecycle(owner, lens.cameraSelector, analysis)
        while (true) {
            val reading = withTimeoutOrNull(3000) { results.receive() }
            when {
                reading == null || reading.unavailable -> {
                    enrollment.add(null)
                    sample(null, reading?.message ?: "카메라 응답 대기 중")
                }
                profile != null -> {
                    val present = reading.face?.let(profile::matches) == true
                    sample(present, when {
                        reading.face == null -> reading.message
                        present -> "등록된 얼굴 확인"
                        else -> "등록된 얼굴과 다릅니다."
                    })
                }
                else -> {
                    val template = enrollment.add(reading.face)
                    if (template != null) {
                        withContext(Dispatchers.IO) { DoorWatchFaceStore.save(context, template) }
                        return
                    }
                    sample(null, when {
                        reading.face == null -> reading.message
                        enrollment.count == 0 -> "같은 얼굴로 다시 시도해 주세요."
                        else -> "정면을 유지해 주세요. ${enrollment.count}/${DoorWatchFaceTemplate.Enrollment.REQUIRED}"
                    })
                }
            }
        }
    } finally {
        analysis.clearAnalyzer()
        provider.unbind(analysis)
        results.cancel()
    }
}

private class FaceRead(
    val message: String,
    val face: DoorWatchFaceTemplate? = null,
    val unavailable: Boolean = false
)

private class FaceNetworks(context: Context) {
    init { check(OpenCVLoader.initLocal()) }

    private val detector = model(context, "face_detection_yunet_2023mar.onnx") {
        FaceDetectorYN.create(it, "", Size(640.0, 480.0), 0.8f)
    }
    private val recognizer = model(context, "face_recognition_sface_2021dec.onnx") {
        FaceRecognizerSF.create(it, "")
    }

    // OpenCV's file loader avoids materializing the 37 MiB network in the Java heap.
    private fun <T> model(context: Context, name: String, load: (String) -> T): T {
        val model = File.createTempFile("doorwatch-", ".onnx", context.cacheDir)
        try {
            context.assets.open("doorwatch/$name").use { input ->
                model.outputStream().use { input.copyTo(it) }
            }
            return load(model.absolutePath)
        } finally {
            model.delete()
        }
    }

    fun read(image: ImageProxy, enrolling: Boolean): FaceRead {
        val plane = image.planes[0]
        check(plane.pixelStride == 4 && plane.buffer.isDirect)
        val rgba = Mat(image.height, image.width, CvType.CV_8UC4, plane.buffer, plane.rowStride.toLong())
        val frame = Mat()
        val faces = Mat()
        val aligned = Mat()
        val feature = Mat()
        try {
            Imgproc.cvtColor(rgba, frame, Imgproc.COLOR_RGBA2BGR)
            when (image.imageInfo.rotationDegrees) {
                90 -> Core.rotate(frame, frame, Core.ROTATE_90_CLOCKWISE)
                180 -> Core.rotate(frame, frame, Core.ROTATE_180)
                270 -> Core.rotate(frame, frame, Core.ROTATE_90_COUNTERCLOCKWISE)
            }
            val scale = 640.0 / maxOf(frame.cols(), frame.rows())
            if (scale < 1.0) Imgproc.resize(frame, frame, Size(), scale, scale, Imgproc.INTER_AREA)
            // Android camera privacy controls can produce all-black frames.
            val green = Core.mean(frame).`val`[1]
            if (green < 5 || green > 250) return FaceRead("카메라와 조명을 확인해 주세요.", unavailable = true)
            detector.setInputSize(frame.size())
            detector.detect(frame, faces)
            if (faces.empty()) return FaceRead("카메라 정면을 바라봐 주세요.")
            if (faces.rows() != 1) return FaceRead("한 분만 카메라 앞에 서 주세요.")
            val width = faces.get(0, 2)[0]
            if (width < (if (enrolling) 96.0 else 64.0)) return FaceRead("조금 더 가까이 와 주세요.")
            recognizer.alignCrop(frame, faces, aligned)
            recognizer.feature(aligned, feature)
            val raw = FloatArray(DoorWatchFaceTemplate.DIMENSIONS)
            check(feature.total() == raw.size.toLong())
            feature.get(0, 0, raw)
            return FaceRead("", DoorWatchFaceTemplate.from(raw))
        } finally {
            feature.release()
            aligned.release()
            faces.release()
            frame.release()
            rgba.release()
        }
    }
}
