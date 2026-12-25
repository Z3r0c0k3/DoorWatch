package dev.frontconsole.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

internal data class PortalPc(
    val id: String, val platform: String, val name: String, val enabled: Boolean,
    val display: MacDisplay? = null, val change: DisplayChange? = null
)
internal data class ClipPart(val name: String, val size: Int)
internal data class PortalClip(
    val id: String, val sender: String, val kind: String, val files: List<ClipPart>, val expiresAt: Long
) {
    val size = files.sumOf { it.size }

    fun json() = JSONObject().put("id", id).put("sender", sender).put("kind", kind)
        .put("expires_at", expiresAt).put("files", JSONArray().also { array ->
            files.forEach { array.put(JSONObject().put("name", it.name).put("size", it.size)) }
        })
}
internal data class PortalState(
    val pcs: List<PortalPc> = emptyList(), val selectedId: String? = null,
    val clip: PortalClip? = null, val feedback: String? = null
) {
    val selected get() = pcs.firstOrNull { it.id == selectedId }
}

internal class PortalError(val status: Int) : Exception()

private const val CHUNK = 512 * 1024
private const val MAX_BYTES = 32 * 1024 * 1024
private const val CLIP_TTL = 15 * 60_000L
private val mediaActions = setOf("previous", "play_pause", "next", "volume_down", "mute", "volume_up")

// One unpublished upload and one published item. Allocate only the pages actually received.
// Neither content nor filenames go through Room, saved instance state, logs or the filesystem.
private class Transfer(val owner: String, var info: PortalClip) {
    private val pages = ArrayList<ByteArray>()
    var received = 0
        private set

    fun append(offset: Int, bytes: ByteArray) {
        if (offset != received) throw PortalError(409)
        if (bytes.isEmpty() || bytes.size > CHUNK || received + bytes.size > info.size) throw PortalError(413)
        var pos = 0
        while (pos < bytes.size) {
            val inPage = received % CHUNK
            if (inPage == 0) pages.add(ByteArray(minOf(CHUNK, info.size - received)))
            val len = minOf(CHUNK - inPage, bytes.size - pos)
            bytes.copyInto(pages.last(), inPage, pos, pos + len)
            pos += len
            received += len
        }
    }

    fun read(offset: Int): ByteArray {
        if (offset !in 0 until received) throw PortalError(400)
        val page = pages[offset / CHUNK]
        return if (offset % CHUNK == 0) page else page.copyOfRange(offset % CHUNK, page.size)
    }
}

private fun JSONObject.position(field: String): Int {
    val number = get(field)
    if (number !is Int && number !is Long) throw PortalError(400)
    if ((number as Number).toLong() !in 0L..MAX_BYTES.toLong()) throw PortalError(413)
    return number.toInt()
}

private fun String.validLabel() = isNotBlank() && none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
private val reservedName = Regex("""CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|(?:COM|LPT)[1-9¹²³]""", RegexOption.IGNORE_CASE)
private fun validFileName(name: String) = name.codePointCount(0, name.length) in 1..200 && name.validLabel() &&
    !reservedName.matches(name.substringBefore('.').trimEnd()) &&
    !name.endsWith('.') && !name.endsWith(' ') && name.none { it in "/\\:*?\"<>|" }

internal class PortalHub(private val clock: () -> Long = System::currentTimeMillis) {
    private data class Command(val id: String, val target: String, val action: String, val deadline: Long)
    private val model = MutableStateFlow(PortalState())
    val state = model.asStateFlow()
    private val lastSeen = mutableMapOf<String, Long>()
    private val queue = ArrayDeque<Command>()
    private var pending: Transfer? = null
    private var shared: Transfer? = null
    private var feedbackUntil = 0L

    @Synchronized fun reset() {
        pending = null
        shared = null
        lastSeen.clear()
        queue.clear()
        model.value = PortalState()
    }

    @Synchronized fun forget(id: String) {
        lastSeen.remove(id)
        queue.removeAll { it.target == id }
        if (pending?.owner == id) pending = null
        if (shared?.owner == id) shared = null
        val current = model.value
        model.value = current.copy(pcs = current.pcs.filterNot { it.id == id },
            selectedId = current.selectedId?.takeUnless { it == id }, clip = shared?.info, feedback = null)
    }

    @Synchronized fun expire() {
        val now = clock()
        val current = model.value
        if ((pending?.info?.expiresAt ?: Long.MAX_VALUE) <= now) pending = null
        if ((shared?.info?.expiresAt ?: Long.MAX_VALUE) <= now) shared = null
        lastSeen.entries.removeAll { now - it.value >= 10_000 }
        val timeout = queue.removeAll { now >= it.deadline }
        val peers = current.pcs.mapNotNull { pc ->
            when {
                pc.id !in lastSeen -> null
                pc.change == null || now < pc.change.until -> pc
                pc.change is DisplayChange.Pending -> pc.copy(change = DisplayChange.Finished("시간 초과", now))
                else -> pc.copy(change = null)
            }
        }
        model.value = current.copy(pcs = peers,
            clip = shared?.info, feedback = current.feedback?.takeIf { now < feedbackUntil })
        if (timeout) feedback("응답 시간이 지났어요")
    }

    private fun feedback(message: String) {
        feedbackUntil = clock() + 3_000
        model.value = model.value.copy(feedback = message)
    }

    @Synchronized fun select(id: String) {
        expire()
        if (model.value.pcs.any { it.id == id } && id != model.value.selectedId) {
            queue.clear()
            model.value = model.value.copy(selectedId = id, feedback = null)
        }
    }

    @Synchronized fun send(target: String, action: String) {
        expire()
        val pc = model.value.selected
        when {
            pc?.id != target -> feedback("제어할 PC를 선택해 주세요")
            !pc.enabled -> feedback("PC에서 미디어 제어를 켜 주세요")
            action !in mediaActions -> throw PortalError(400)
            queue.size >= 6 -> feedback("앞선 명령을 처리 중이에요")
            else -> {
                queue.addLast(Command(UUID.randomUUID().toString(), target, action, clock() + 8_000))
                feedback("전송 중")
            }
        }
    }

    @Synchronized fun switchDisplay(id: String, target: MacScreen) {
        expire()
        val current = model.value
        val pc = current.pcs.find { it.id == id && it.platform == "macos" } ?: return
        val display = pc.display ?: return
        if (!display.enabled || !display.available(target) || display.main == target ||
            pc.change is DisplayChange.Pending) return
        val change = DisplayChange.Pending(target, clock())
        model.value = current.copy(pcs = current.pcs.map { if (it.id == id) it.copy(change = change) else it })
    }

    private fun poll(id: String, body: JSONObject): JSONObject {
        val platform = body.getString("platform")
        val name = body.getString("name").trim()
        if (platform !in listOf("windows", "macos") || name.length > 48 || !name.validLabel()) throw PortalError(400)
        val current = model.value
        val now = clock()
        val display = if (platform == "macos") MacDisplay.parse(body.optJSONObject("display")) else null
        val change = current.pcs.find { it.id == id }?.change
        val pc = PortalPc(id, platform, name, body.getBoolean("media_enabled"), display,
            if (change is DisplayChange.Pending) change.onPoll(display, body, now) else change)
        lastSeen[id] = now
        val peers = if (current.pcs.any { it.id == id }) current.pcs.map { if (it.id == id) pc else it }
            else current.pcs + pc
        model.value = current.copy(pcs = peers, selectedId = current.selectedId ?: id)
        val head = queue.firstOrNull()
        if (head?.target == id && body.optString("ack_id") == head.id && body.opt("ack_ok") is Boolean) {
            queue.removeFirst()
            feedback(if (body.getBoolean("ack_ok")) "제어 완료" else "PC에서 실행하지 못했어요")
        }
        if (!pc.enabled && queue.removeAll { it.target == id }) feedback("PC에서 제어를 껐어요")
        val command = (pc.change as? DisplayChange.Pending)?.command() ?: queue.firstOrNull()?.takeIf { it.target == id }?.let {
            JSONObject().put("id", it.id).put("action", it.action)
        }
        return JSONObject().put("command", command ?: JSONObject.NULL).put("clip", shared?.info?.json() ?: JSONObject.NULL)
    }

    private fun begin(owner: String, body: JSONObject): JSONObject {
        val kind = body.getString("kind")
        val array = body.getJSONArray("files")
        if (kind !in listOf("text", "image", "files") || array.length() !in 1..16 ||
            kind != "files" && array.length() != 1) throw PortalError(400)
        val parts = List(array.length()) { i ->
            val file = array.getJSONObject(i)
            val name = file.getString("name")
            if (!validFileName(name)) throw PortalError(400)
            ClipPart(name, file.position("size"))
        }
        if (parts.sumOf { it.size } !in 1..MAX_BYTES) throw PortalError(413)
        if (parts.distinctBy { it.name.lowercase() }.size != parts.size) throw PortalError(400)
        if (pending?.owner?.let { it != owner } == true) throw PortalError(409)
        val sender = model.value.pcs.find { it.id == owner }?.name ?: "PC"
        val clip = PortalClip(UUID.randomUUID().toString(), sender, kind, parts, clock() + 90_000)
        pending = Transfer(owner, clip)
        return JSONObject().put("id", clip.id)
    }

    @Synchronized fun clear(id: String) {
        if (shared?.info?.id != id) throw PortalError(404)
        shared = null
        model.value = model.value.copy(clip = null)
    }

    @Synchronized fun route(deviceId: String, path: String, body: JSONObject): JSONObject {
        expire()
        when (path) {
            "/control/poll" -> return poll(deviceId, body)
            "/clip/begin" -> return begin(deviceId, body)
        }
        val id = body.getString("id")
        when (path) {
            "/clip/put", "/clip/commit" -> {
                val transfer = pending?.takeIf { it.info.id == id && it.owner == deviceId } ?: throw PortalError(404)
                if (path == "/clip/put") {
                    val data = body.getString("data")
                    if (data.length > (CHUNK + 2) / 3 * 4) throw PortalError(413)
                    transfer.append(body.position("offset"), Base64.getDecoder().decode(data))
                    transfer.info = transfer.info.copy(expiresAt = clock() + 90_000)
                    return JSONObject().put("offset", transfer.received)
                }
                if (transfer.received != transfer.info.size) throw PortalError(409)
                transfer.info = transfer.info.copy(expiresAt = clock() + CLIP_TTL)
                shared = transfer
                pending = null
                model.value = model.value.copy(clip = transfer.info)
            }
            "/clip/get" -> {
                val transfer = shared?.takeIf { it.info.id == id } ?: throw PortalError(404)
                val data = transfer.read(body.position("offset"))
                return JSONObject().put("data", Base64.getEncoder().encodeToString(data))
            }
            "/clip/clear" -> clear(id)
            else -> throw PortalError(404)
        }
        return JSONObject().put("ok", true)
    }
}
