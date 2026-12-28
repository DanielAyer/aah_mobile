package io.github.danielayer.stttts.terminal

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.io.IOException
import java.util.UUID

/**
 * A recorded voice memo waiting to go to simon. Audio is 16 kHz mono 16-bit PCM in
 * <dir>/<id>.pcm; the queue (order, schedule) is <dir>/index.json.
 *
 * sendAt: 0 = as soon as connected, else not before this time (ms since the epoch).
 * held: SaH heard no speech in it, so it isn't retried until rescheduled.
 */
data class Memo(
    val id: String,
    val recordedAt: Long,
    val durationMs: Long,
    val sendAt: Long = 0L,
    val held: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("recordedAt", recordedAt)
        .put("durationMs", durationMs).put("sendAt", sendAt).put("held", held)

    companion object {
        fun fromJson(o: JSONObject) = Memo(o.getString("id"), o.getLong("recordedAt"),
            o.optLong("durationMs"), o.optLong("sendAt"), o.optBoolean("held"))
    }
}

/** A memo being recorded. Each frame goes straight to <id>.<recordedAt>.part, so whatever was
 *  said survives the app being closed; Outbox.recover() turns leftovers into memos. */
class Recording internal constructor(val id: String, val recordedAt: Long, internal val file: File) {
    private val out = FileOutputStream(file)
    private var open = true

    /** Bytes kept so far. */
    @Volatile var size = 0L
        private set

    /** Add a frame; ignored once closed. Throws IOException if it can't be stored. */
    @Synchronized fun write(frame: ByteArray) {
        if (!open) return
        out.write(frame)
        size += frame.size
    }

    /** True only for the first caller, so a recording is finished once. */
    @Synchronized internal fun close(): Boolean {
        if (!open) return false
        open = false
        runCatching { out.close() }
        return true
    }
}

/** The memo queue, in send order. Every method is safe to call from any thread. */
class Outbox(private val dir: File) {
    private companion object {
        const val PART = ".part"
        const val MIN_BYTES = Protocol.FRAME_BYTES * 10L     // under 200 ms isn't kept
    }

    private val index = File(dir, "index.json")

    init { dir.mkdirs() }

    @Synchronized fun list(): List<Memo> {
        if (!index.exists()) return emptyList()
        return try {
            val arr = JSONArray(index.readText())
            (0 until arr.length()).map { Memo.fromJson(arr.getJSONObject(it)) }
                .filter { File(dir, "${it.id}.pcm").exists() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized private fun save(memos: List<Memo>) {
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(JSONArray().apply { memos.forEach { put(it.toJson()) } }.toString())
        tmp.renameTo(index)
    }

    @Synchronized fun startRecording(recordedAt: Long): Recording {
        val id = UUID.randomUUID().toString().take(12)
        return Recording(id, recordedAt, File(dir, "$id.$recordedAt$PART"))
    }

    /** Close a recording and queue it. Null if it was too short to keep, or already finished. */
    @Synchronized fun finish(rec: Recording): Memo? =
        if (rec.close()) keep(rec.id, rec.recordedAt, rec.file) else null

    /** Queue recordings cut off when the app was closed. Call once, before recording starts. */
    @Synchronized fun recover(): List<Memo> =
        dir.listFiles().orEmpty().filter { it.name.endsWith(PART) }.mapNotNull { f ->
            val parts = f.name.removeSuffix(PART).split(".")
            val at = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            Triple(parts[0], at, f)
        }.sortedBy { it.second }.mapNotNull { (id, at, f) -> keep(id, at, f) }

    private fun keep(id: String, recordedAt: Long, part: File): Memo? {
        if (part.length() < MIN_BYTES) { part.delete(); return null }
        // A cut-off write can leave half a sample at the end.
        if (part.length() % 2 != 0L) RandomAccessFile(part, "rw").use { it.setLength(it.length() - 1) }
        val memo = Memo(id, recordedAt, part.length() / 2 * 1000L / Protocol.AUDIO_IN_RATE)
        // Index first: if we stop between the two steps, the .part is still there to recover.
        save(list() + memo)
        if (!part.renameTo(File(dir, "$id.pcm"))) throw IOException("Could not store the memo")
        return memo
    }

    @Synchronized fun pcm(id: String): ByteArray? =
        File(dir, "$id.pcm").takeIf { it.exists() }?.readBytes()

    @Synchronized fun remove(id: String) {
        File(dir, "$id.pcm").delete()
        save(list().filter { it.id != id })
    }

    /** Move one place earlier (delta = -1) or later (+1) in the queue. */
    @Synchronized fun move(id: String, delta: Int) {
        val memos = list().toMutableList()
        val i = memos.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j < 0 || j >= memos.size) return
        memos.add(j, memos.removeAt(i))
        save(memos)
    }

    @Synchronized fun sortByTime() = save(list().sortedBy { it.recordedAt })

    /** Send at this time (0 = as soon as connected). Also clears "held". */
    @Synchronized fun schedule(id: String, sendAt: Long) =
        save(list().map { if (it.id == id) it.copy(sendAt = sendAt, held = false) else it })

    @Synchronized fun hold(id: String) =
        save(list().map { if (it.id == id) it.copy(held = true) else it })

    /** Memos ready to send now, in queue order. */
    fun due(now: Long): List<Memo> = list().filter { !it.held && it.sendAt <= now }
}
