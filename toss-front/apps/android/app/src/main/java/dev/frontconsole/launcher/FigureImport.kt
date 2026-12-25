package dev.frontconsole.launcher

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val MIB = 1024 * 1024
private const val EMBEDDED_ONLY = "파일 안에 모델과 이미지를 모두 포함한 GLB를 선택해 주세요."
private class FigureError(message: String) : IllegalArgumentException(message)

/** Blocking. Limit bytes while reading because a document provider may not know the file size. */
internal fun readFigure(context: Context, uri: Uri): ByteArray {
    val bytes = try {
        val stream = context.contentResolver.openInputStream(uri) ?: throw FigureError("파일을 열 수 없어요.")
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val block = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(block)
                if (read <= 0) break
                if (out.size() + read > 16 * MIB) throw FigureError("16MiB 이하의 GLB를 선택해 주세요.")
                out.write(block, 0, read)
            }
            out.toByteArray()
        }
    } catch (e: FigureError) {
        throw e
    } catch (_: Exception) {
        throw FigureError("파일을 열 수 없어요. 다시 선택해 주세요.")
    }
    try {
        validateFigure(bytes)
    } catch (e: FigureError) {
        throw e
    } catch (_: Exception) {
        throw FigureError("올바른 GLB 2.0 파일을 선택해 주세요.")
    } catch (_: StackOverflowError) {
        throw FigureError("모델의 구조가 너무 복잡해요.")
    }
    return bytes
}

private fun JSONObject.uint(key: String, default: Int? = null): Int {
    if (default != null && !has(key)) return default
    val value = (get(key) as Number).toDouble()
    check(value >= 0 && value == value.toInt().toDouble())
    return value.toInt()
}

private fun JSONArray.objects() = (0 until length()).asSequence().map { getJSONObject(it) }

private fun validateFigure(bytes: ByteArray) {
    val glb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    check(glb.int == 0x46546C67 && glb.int == 2 && glb.int == bytes.size)
    val jsonSize = glb.int
    check(glb.int == 0x4E4F534A && jsonSize in 4..(4 * MIB) && jsonSize % 4 == 0)
    val json = JSONTokener(bytes.decodeToString(20, 20 + jsonSize, throwOnInvalidSequence = true))
    val model = json.nextValue() as JSONObject
    check(json.nextClean() == '\u0000' && model.getJSONObject("asset").getString("version") == "2.0")
    glb.position(20 + jsonSize)
    val binSize = glb.int
    check(glb.int == 0x004E4942 && binSize == glb.remaining() && binSize % 4 == 0)
    val buffers = model.getJSONArray("buffers")
    if (buffers.length() != 1 || buffers.getJSONObject(0).has("uri")) throw FigureError(EMBEDDED_ONLY)
    val length = buffers.getJSONObject(0).uint("byteLength")
    check(binSize - length in 0..3)

    val views = model.getJSONArray("bufferViews")
    for (view in views.objects()) {
        check(view.uint("buffer") == 0 && view.uint("byteLength") in 1..(length - view.uint("byteOffset", 0)))
        if (view.has("byteStride")) check(view.uint("byteStride") in 4..252 && view.uint("byteStride") % 4 == 0)
        if (view.optJSONObject("extensions")?.has("EXT_meshopt_compression") == true)
            throw FigureError("압축하지 않은 GLB를 선택해 주세요.")
    }
    var pixels = 0L
    if (model.has("images")) for (image in model.getJSONArray("images").objects()) {
        if (image.has("uri")) throw FigureError(EMBEDDED_ONLY)
        val view = views.getJSONObject(image.uint("bufferView"))
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, glb.position() + view.uint("byteOffset", 0), view.uint("byteLength"), info)
        if (info.outMimeType !in listOf("image/png", "image/jpeg") || image.getString("mimeType") != info.outMimeType)
            throw FigureError("PNG 또는 JPEG 이미지가 포함된 GLB를 선택해 주세요.")
        pixels += info.outWidth.toLong() * info.outHeight
        if (info.outWidth !in 1..4096 || info.outHeight !in 1..4096 || pixels > 32L * MIB)
            throw FigureError("모델에 포함된 이미지 크기를 줄여 주세요.")
    }

    val accessors = model.getJSONArray("accessors")
    var expanded = 0L
    for (accessor in accessors.objects()) {
        val unit = when (accessor.uint("componentType")) {
            5120, 5121 -> 1
            5122, 5123 -> 2
            5125, 5126 -> 4
            else -> error("componentType")
        }
        val components = when (accessor.getString("type")) {
            "SCALAR" -> 1
            "VEC2" -> 2
            "VEC3" -> 3
            "VEC4", "MAT2" -> 4
            "MAT3" -> 9
            "MAT4" -> 16
            else -> error("type")
        }
        val count = accessor.uint("count")
        val size = unit * components
        expanded += count.toLong() * size
        if (expanded > 96L * MIB || count > 6_000_000) throw FigureError("모델의 데이터가 너무 많아요.")
        check(count > 0)
        if (accessor.has("bufferView")) {
            val view = views.getJSONObject(accessor.uint("bufferView"))
            val stride = view.uint("byteStride", size)
            check(stride >= size && accessor.uint("byteOffset", 0) + (count - 1L) * stride + size <= view.uint("byteLength"))
        }
    }
    var vertices = 0L
    for (mesh in model.getJSONArray("meshes").objects()) {
        for (primitive in mesh.getJSONArray("primitives").objects()) {
            if (primitive.optJSONObject("extensions")?.has("KHR_draco_mesh_compression") == true)
                throw FigureError("압축하지 않은 GLB를 선택해 주세요.")
            val position = accessors.getJSONObject(primitive.getJSONObject("attributes").uint("POSITION"))
            check(position.getString("type") == "VEC3")
            vertices += position.uint("count")
            if (vertices > 1_000_000) throw FigureError("정점이 100만 개 이하인 모델을 선택해 주세요.")
        }
    }
    check(vertices > 0)
}
