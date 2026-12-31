package com.gms.installer.download

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentLinkedQueue

/** The persisted ranges describe bytes on disk, independently of the current concurrency limit. */
internal class SegmentPlan(
    part: File,
    private val metadata: File,
    val total: Long,
    val etag: String?,
    maxWorkers: Int,
    prefix: ByteArray?,
) {
    class Segment(val start: Long, val end: Long, var done: Long) {
        val length: Long get() = end - start + 1
    }

    private val segments: List<Segment>
    private val pending: ConcurrentLinkedQueue<Segment>
    val workerCount: Int
    val initialBytes: Long

    init {
        val sizeLimit = (total / BYTES_PER_WORKER).coerceIn(4L, MAX_WORKERS.toLong())
        val workers = minOf(total, sizeLimit, maxWorkers.toLong()).toInt()
        val saved = readSegments(part)
        segments = saved ?: split(workers)
        if (saved == null) {
            // Mark the file as segmented before preallocating. The streaming path
            // must never mistake unwritten gaps for a contiguous partial download.
            save(sync = true)
            RandomAccessFile(part, "rw").use { output ->
                output.setLength(0)
                output.setLength(total)
                if (prefix != null) {
                    require(prefix.size <= segments.first().length)
                    output.write(prefix)
                    segments.first().done = prefix.size.toLong()
                }
            }
        }
        pending = ConcurrentLinkedQueue(segments.filter { it.done < it.length })
        workerCount = minOf(workers, pending.size)
        initialBytes = segments.sumOf { it.done }
    }

    fun next(): Segment? = pending.poll()

    private fun split(workers: Int): List<Segment> {
        val count = (total / MIN_CHUNK_BYTES).coerceIn(workers.toLong(), workers.toLong() * CHUNKS_PER_WORKER).toInt()
        val size = total / count
        val remainder = total % count
        return List(count) { index ->
            val start = index * size + minOf(index.toLong(), remainder)
            val length = size + if (index < remainder) 1 else 0
            Segment(start, start + length - 1, 0)
        }
    }

    private fun readSegments(part: File): List<Segment>? {
        if (!part.isFile || part.length() != total || !metadata.isFile || metadata.length() > 4096) return null
        return runCatching {
            val json = JSONObject(metadata.readText())
            if (json.getLong("totalBytes") != total || json.optString("etag") != etag.orEmpty()) return null
            val saved = json.getJSONArray("segments")
            if (saved.length() !in 2..(MAX_WORKERS * CHUNKS_PER_WORKER)) return null
            var nextStart = 0L
            List(saved.length()) { index ->
                val entry = saved.getJSONArray(index)
                val segment = Segment(entry.getLong(0), entry.getLong(1), entry.getLong(2))
                if (segment.start != nextStart || segment.end !in segment.start until total ||
                    segment.done !in 0..segment.length
                ) return null
                nextStart = segment.end + 1
                segment
            }.takeIf { nextStart == total }
        }.getOrNull()
    }

    @Synchronized fun advance(segment: Segment, written: Long, sync: Boolean = false) {
        if (written <= segment.done) return
        val previous = segment.done
        segment.done = written
        try {
            save(sync)
        } catch (e: IOException) {
            segment.done = previous
            throw e
        }
    }

    private fun save(sync: Boolean) {
        val entries = JSONArray()
        segments.forEach { entries.put(JSONArray().put(it.start).put(it.end).put(it.done)) }
        val json = JSONObject().put("totalBytes", total).put("segments", entries)
        etag?.let { json.put("etag", it) }
        val temporary = File(metadata.path + ".tmp")
        temporary.outputStream().use {
            it.write(json.toString().toByteArray(Charsets.UTF_8))
            if (sync) it.fd.sync()
        }
        ApkDownloadManager.replaceFile(temporary, metadata)
    }

    companion object {
        const val MAX_WORKERS = 8
        private const val CHUNKS_PER_WORKER = 3
        private const val BYTES_PER_WORKER = 4L * 1024 * 1024
        private const val MIN_CHUNK_BYTES = 2L * 1024 * 1024
    }
}
