package com.gms.installer.download

import android.os.Build
import com.gms.installer.data.net.HttpClientFactory
import com.gms.installer.data.net.consumeResponse
import com.gms.installer.model.RemotePackageVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.gms.installer.model.InstallerException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

class ApkDownloadManager(
    private val downloadDir: File,
    client: OkHttpClient = HttpClientFactory.createDownloadClient(),
    private val minSegmentedBytes: Long = DEFAULT_MIN_SEGMENTED_BYTES,
    private val defaultMaxThreads: Int = 4,
) {
    data class Progress(
        val bytesRead: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val etaSeconds: Long? = null,
        val activeThreads: Int = 1,
    )

    @Volatile var parallelEnabled: Boolean = true
    @Volatile private var client = client
    private val activeCalls = ConcurrentHashMap<String, MutableSet<Call>>()
    private val activeFiles = mutableSetOf<File>()
    private val taskLock = Any()

    suspend fun download(
        version: RemotePackageVersion,
        resolvedUrl: String = version.downloadUrl,
        extraHeaders: Map<String, String> = emptyMap(),
        taskKey: String = version.packageName,
        onProgress: (Progress) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val hash = (version.fileSha1 ?: version.fileMd5)?.take(8)?.lowercase()
            ?.replace(UNSAFE_FILE_NAME, "_") ?: "nohash"
        val safePackage = version.packageName.replace(UNSAFE_FILE_NAME, "_")
        val target = File(downloadDir, "${safePackage}_${version.versionCode}_$hash.${version.fileType.name.lowercase()}")
        val task = synchronized(taskLock) {
            if (activeCalls.containsKey(taskKey) || !activeFiles.add(target)) {
                throw InstallerException("安装包已有下载任务")
            }
            DownloadTask(taskKey, client).also { activeCalls[taskKey] = it.calls }
        }
        try {
            downloadPackage(task, version, resolvedUrl, extraHeaders, target, onProgress)
        } finally {
            synchronized(taskLock) {
                if (activeCalls[taskKey] === task.calls) activeCalls.remove(taskKey)
                activeFiles.remove(target)
            }
        }
    }

    suspend fun download(
        version: RemotePackageVersion,
        resolvedUrl: String,
        extraHeaders: Map<String, String>,
        progress: (Progress) -> Unit,
    ): File = download(version, resolvedUrl, extraHeaders, onProgress = progress)

    private suspend fun downloadPackage(
        task: DownloadTask,
        version: RemotePackageVersion,
        resolvedUrl: String,
        extraHeaders: Map<String, String>,
        target: File,
        onProgress: (Progress) -> Unit,
    ): File {
        downloadDir.mkdirs()
        if (isValid(target, version)) {
            task.checkActive()
            onProgress(Progress(target.length(), target.length(), 0))
            return target
        }
        val part = File(target.path + ".part")
        val metadata = File(part.path + ".meta")
        val urls = listOfNotNull(resolvedUrl, version.mirrorUrl?.takeIf(String::isNotBlank)).distinct()
        var lastError: IOException? = null
        for ((index, url) in urls.withIndex()) {
            task.checkActive()
            if (index > 0) discardSegments(part, metadata)
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT)
                .apply { extraHeaders.forEach(::header) }
                .header("Accept-Encoding", "identity")
                .removeHeader("Range")
                .build()
            try {
                val expectedSize = version.fileSizeBytes
                val total = if (parallelEnabled && defaultMaxThreads >= 2 &&
                    (expectedSize <= 0 || expectedSize >= minSegmentedBytes)
                ) probe(task, request) else null
                val threads = minOf(defaultMaxThreads.toLong(), MAX_THREADS.toLong(), total ?: 0).toInt()
                val downloadedInParallel = if (total != null && total >= minSegmentedBytes && threads >= 2 &&
                    (expectedSize <= 0 || expectedSize == total)
                ) {
                    try {
                        downloadSegments(task, request, part, metadata, total, threads, onProgress)
                        true
                    } catch (_: RangeRejectedException) {
                        task.checkActive()
                        false
                    }
                } else false
                if (!downloadedInParallel) {
                    discardSegments(part, metadata)
                    retryNetwork(task) { downloadSingle(task, request, part, expectedSize, onProgress) }
                }
                coroutineContext.ensureActive()
                task.checkActive()
                if (!isValid(part, version)) {
                    deleteIfPresent(part)
                    deleteIfPresent(metadata)
                    throw InstallerException("安装包校验失败：文件大小、ZIP 文件头或摘要不匹配")
                }
                coroutineContext.ensureActive()
                synchronized(taskLock) {
                    task.checkActive()
                    replaceFile(part, target)
                    deleteIfPresent(metadata)
                }
                return target
            } catch (e: IOException) {
                task.checkActive()
                lastError = e
            }
        }
        val reason = when (lastError) {
            is InstallerException -> lastError.message
            null -> "无可用下载地址"
            else -> "请检查网络连接与存储空间后重试"
        }
        throw InstallerException("下载失败：$reason", lastError)
    }

    private suspend fun probe(task: DownloadTask, request: Request): Long? = try {
        task.request(request.withRange("0-0")) { response ->
            if (response.code == 206) response.contentRange()
                ?.takeIf { it.start == 0L && it.end == 0L }?.total else null
        }
    } catch (_: IOException) {
        task.checkActive()
        null
    }

    private suspend fun downloadSegments(
        task: DownloadTask,
        request: Request,
        part: File,
        metadata: File,
        total: Long,
        threads: Int,
        onProgress: (Progress) -> Unit,
    ) = coroutineScope {
        val checkpoint = SegmentCheckpoint(metadata, total, readSegments(part, metadata, total) ?: run {
            val size = total / threads
            val remainder = total % threads
            List(threads) { index ->
                val start = index * size + minOf(index.toLong(), remainder)
                val length = size + if (index < remainder) 1 else 0
                Segment(start, start + length - 1, 0)
            }.also {
                SegmentCheckpoint(metadata, total, it).save()
                RandomAccessFile(part, "rw").use { output ->
                    output.setLength(0)
                    output.setLength(total)
                }
            }
        })
        val pending = checkpoint.segments.filter { it.done < it.length }
        val progress = ProgressMeter(checkpoint.segments.sumOf { it.done }, total, pending.size, onProgress)
        progress.report()
        for (segment in pending) {
            launch(Dispatchers.IO) {
                retryNetwork(task) {
                    val start = segment.start + segment.done
                    task.request(request.withRange("$start-${segment.end}")) { response ->
                        if (response.code != 206 || response.contentRange() != ContentRange(start, segment.end, total)) {
                            throw RangeRejectedException()
                        }
            val body = response.body ?: throw InstallerException("服务器返回空内容")
                        val length = body.contentLength()
                        if (length >= 0 && length != segment.end - start + 1) throw RangeRejectedException()
                        RandomAccessFile(part, "rw").use { output ->
                            output.seek(start)
                            var written = segment.done
                            val finalCheckpoint: Result<Unit>
                            try {
                                val input = body.byteStream()
                                val buffer = ByteArray(BUFFER_SIZE)
                                while (written < segment.length) {
                                    task.checkActive()
                                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), segment.length - written).toInt())
                    if (count < 0) throw InstallerException("分片响应提前结束")
                                    output.write(buffer, 0, count)
                                    written += count
                                    progress.add(count)
                                    if (written < segment.length && written - segment.done >= CHECKPOINT_BYTES) {
                                        checkpoint.advance(segment, written)
                                    }
                                }
                            } finally {
                                finalCheckpoint = runCatching {
                                    output.fd.sync()
                                    checkpoint.advance(segment, written, sync = true)
                                }
                            }
                            finalCheckpoint.getOrThrow()
                        }
                    }
                }
                progress.finishThread()
            }
        }
    }

    private suspend fun downloadSingle(
        task: DownloadTask,
        request: Request,
        part: File,
        expectedSize: Long,
        onProgress: (Progress) -> Unit,
    ) {
        var offset = part.length().takeIf { expectedSize <= 0 || it < expectedSize } ?: 0
        while (true) {
            val restart = task.request(if (offset > 0) request.withRange("$offset-") else request) { response ->
                if (response.code == 416 && offset > 0) {
                    deleteIfPresent(part)
                    return@request true
                }
                if (!response.isSuccessful) throw HttpStatusException(response.code)
                val range = response.contentRange()
                val start = if (response.code == 206) offset else 0
                val invalidRange = if (range == null) {
                    response.code == 206 && (start == 0L || expectedSize <= 0 || response.header("Content-Range") != null)
                } else range.start != start || range.end != range.total - 1
                if (invalidRange) {
                    deleteIfPresent(part)
                        throw InstallerException("单线程断点响应范围无效")
                }
                val body = response.body ?: throw InstallerException("服务器返回空内容")
                val total = when {
                    expectedSize > 0 -> expectedSize
                    range != null -> range.total
                    body.contentLength() >= 0 -> start + body.contentLength()
                    else -> 0
                }
                val progress = ProgressMeter(start, total, 1, onProgress)
                progress.report()
                RandomAccessFile(part, "rw").use { output ->
                    if (start > 0) output.seek(start) else output.setLength(0)
                    val input = body.byteStream()
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        task.checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        progress.add(count)
                    }
        if (total > 0 && output.length() != total) throw InstallerException("下载长度与预期不符")
                }
                progress.finishThread()
                false
            }
            if (!restart) return
            offset = 0
        }
    }

    private suspend fun retryNetwork(task: DownloadTask, action: suspend () -> Unit) {
        repeat(MAX_NETWORK_ATTEMPTS) { attempt ->
            task.checkActive()
            try {
                action()
                return
            } catch (e: IOException) {
                task.checkActive()
                coroutineContext.ensureActive()
                if (e is HttpStatusException || e is RangeRejectedException || attempt == MAX_NETWORK_ATTEMPTS - 1) throw e
            }
        }
    }

    fun cancel(taskKey: String) = synchronized(taskLock) {
        activeCalls.remove(taskKey)?.forEach(Call::cancel)
    }

    fun cancel() = cancelAll()

    fun cancelAll() = synchronized(taskLock) {
        activeCalls.values.forEach { calls -> calls.forEach(Call::cancel) }
        activeCalls.clear()
    }

    fun setHttpProxy(proxyAddress: String?) {
        val proxy = HttpClientFactory.parseProxy(proxyAddress)
        replaceClient(client.newBuilder().proxy(proxy).build())
    }

    internal fun replaceClient(client: OkHttpClient) = synchronized(taskLock) {
        cancelAll()
        this.client = client
    }

    fun cacheSizeBytes(): Long = downloadDir.walkTopDown().filter(File::isFile).sumOf(File::length)

    fun clearCache(): Boolean = synchronized(taskLock) {
        cancelAll()
        if (activeFiles.isNotEmpty()) return@synchronized false
        val results = downloadDir.listFiles()?.map { it.deleteRecursively() }
        !downloadDir.exists() || results?.all { it } == true
    }

    private inner class DownloadTask(private val key: String, private val client: OkHttpClient) {
        val calls = mutableSetOf<Call>()

        fun checkActive() {
            if (activeCalls[key] !== calls) throw CancellationException("下载已取消")
        }

        suspend fun <T> request(request: Request, consume: (Response) -> T): T {
            coroutineContext.ensureActive()
            val call = synchronized(taskLock) {
                checkActive()
                client.newCall(request).also { calls.add(it) }
            }
            try {
                val context = coroutineContext
                return call.consumeResponse { response ->
                    context.ensureActive()
                    checkActive()
                    consume(response)
                }
            } finally {
                synchronized(taskLock) { calls.remove(call) }
            }
        }
    }

    private fun readSegments(part: File, metadata: File, total: Long): List<Segment>? {
        if (!part.isFile || part.length() != total || !metadata.isFile || metadata.length() > 4096) return null
        return runCatching {
            val json = JSONObject(metadata.readText())
            if (json.getLong("totalBytes") != total) return null
            val saved = json.getJSONArray("segments")
            if (saved.length() !in 2..MAX_THREADS) return null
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

    private data class Segment(val start: Long, val end: Long, var done: Long) {
        val length: Long get() = end - start + 1
    }

    private class SegmentCheckpoint(private val file: File, private val total: Long, val segments: List<Segment>) {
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

        fun save(sync: Boolean = true) {
            val entries = JSONArray()
            segments.forEach { entries.put(JSONArray().put(it.start).put(it.end).put(it.done)) }
            val json = JSONObject().put("totalBytes", total).put("segments", entries)
            val temporary = File(file.path + ".tmp")
            temporary.outputStream().use {
                it.write(json.toString().toByteArray(Charsets.UTF_8))
                if (sync) it.fd.sync()
            }
            replaceFile(temporary, file)
        }
    }

    internal class ProgressMeter(
        private var bytes: Long,
        private val total: Long,
        private var threads: Int,
        private val callback: (Progress) -> Unit,
        private val nanoTime: () -> Long = System::nanoTime,
    ) {
        private var sampleBytes = bytes
        private var sampleAt = nanoTime()
        private var speed = 0.0

        @Synchronized fun add(count: Int) {
            bytes += count
            if (sample()) report()
        }

        @Synchronized fun finishThread() {
            threads--
            sample()
            report()
        }

        fun report() {
            val eta = if (total > bytes && speed > 0) ((total - bytes) / speed).toLong().coerceAtLeast(1) else null
            callback(Progress(bytes, total, speed.toLong(), eta, threads.coerceAtLeast(1)))
        }

        private fun sample(): Boolean {
            val now = nanoTime()
            val elapsed = now - sampleAt
            if (elapsed < SAMPLE_INTERVAL_NS) return false
            val instant = (bytes - sampleBytes) * 1_000_000_000.0 / elapsed
            speed = if (speed <= 0) instant else ALPHA * instant + (1 - ALPHA) * speed
            sampleBytes = bytes
            sampleAt = now
            return true
        }
    }

    private fun Request.withRange(range: String): Request = newBuilder().header("Range", "bytes=$range").build()

    private data class ContentRange(val start: Long, val end: Long, val total: Long)

    private fun Response.contentRange(): ContentRange? {
        val groups = CONTENT_RANGE.matchEntire(header("Content-Range").orEmpty())?.groupValues ?: return null
        val start = groups[1].toLongOrNull() ?: return null
        val end = groups[2].toLongOrNull() ?: return null
        val total = groups[3].toLongOrNull() ?: return null
        return ContentRange(start, end, total).takeIf { start <= end && end < total }
    }

    private fun discardSegments(part: File, metadata: File) {
        if (metadata.exists()) {
            // A preallocated part cannot be resumed as a contiguous stream.
            deleteIfPresent(part)
            deleteIfPresent(metadata)
        }
        deleteIfPresent(File(metadata.path + ".tmp"))
    }

    private suspend fun isValid(file: File, version: RemotePackageVersion): Boolean {
        if (!file.isFile || file.length() < 4) return false
        if (version.fileSizeBytes > 0 && file.length() != version.fileSizeBytes) return false
        file.inputStream().use { input ->
            val magic = ByteArray(4)
            if (input.read(magic) != magic.size || !magic.contentEquals(ZIP_MAGIC)) return false
        }
        val sha1 = version.fileSha1?.takeIf { it.length == 40 && it.matches(HEX_DIGEST) }
        if (sha1 != null && !digest(file, "SHA-1").equals(sha1, ignoreCase = true)) return false
        val md5 = version.fileMd5?.takeIf { it.length == 32 && it.matches(HEX_DIGEST) }
        return md5 == null || digest(file, "MD5").equals(md5, ignoreCase = true)
    }

    private suspend fun digest(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class HttpStatusException(code: Int) : InstallerException("服务器返回 HTTP 状态码 $code")
    private class RangeRejectedException : InstallerException("服务器拒绝分片下载")

    companion object {
        const val DEFAULT_MIN_SEGMENTED_BYTES = 4L * 1024 * 1024
        private const val MAX_THREADS = 4
        private const val BUFFER_SIZE = 64 * 1024
        private const val CHECKPOINT_BYTES = 4 * 1024 * 1024
        private const val MAX_NETWORK_ATTEMPTS = 3
        private const val SAMPLE_INTERVAL_NS = 250_000_000L
        private const val ALPHA = 0.35
        private const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 15; Pixel 9)"
        private val ZIP_MAGIC = byteArrayOf(0x50, 0x4b, 0x03, 0x04)
        private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
        private val UNSAFE_FILE_NAME = Regex("[^A-Za-z0-9._-]")
        private val HEX_DIGEST = Regex("[0-9a-fA-F]{32}|[0-9a-fA-F]{40}")

        private fun deleteIfPresent(file: File) {
        if (file.exists() && !file.delete()) throw InstallerException("无法删除 ${file.name}")
        }

        private fun replaceFile(from: File, to: File) {
            if (Build.VERSION.SDK_INT >= 26 || Build.VERSION.SDK_INT == 0) {
                val source = from.toPath()
                val destination = to.toPath()
                try {
                    Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    return
                } catch (_: IOException) {
                    // Includes AtomicMoveNotSupportedException on emulated storage.
                }
                try {
                    Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING)
                    return
                } catch (_: IOException) {
                    // Continue with the legacy file operations.
                }
            }
            if (from.renameTo(to)) return
            from.copyTo(to, overwrite = true)
            deleteIfPresent(from)
        }
    }
}
