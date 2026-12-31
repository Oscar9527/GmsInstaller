package com.gms.installer.download

import android.os.Build
import com.gms.installer.data.net.HttpClientFactory
import com.gms.installer.data.net.consumeResponse
import com.gms.installer.model.InstallerException
import com.gms.installer.model.RemotePackageVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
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
    private val defaultMaxThreads: Int = SegmentPlan.MAX_WORKERS,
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
    // One extra connection for large HTTP/2 transfers. Multiplexing all ranges
    // over one TCP connection can leave high-latency links underutilized.
    private val secondPool = ConnectionPool()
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
        val expectedSize = version.fileSizeBytes
        val canSegment = parallelEnabled && defaultMaxThreads >= 2 &&
            (expectedSize <= 0 || expectedSize >= minSegmentedBytes)
        val requests = listOfNotNull(resolvedUrl, version.mirrorUrl)
            .mapNotNull { it.toHttpUrlOrNull() }.distinct().map { url ->
                Request.Builder().url(url).header("User-Agent", USER_AGENT)
                    .apply { extraHeaders.forEach(::header) }
                    .header("Accept-Encoding", "identity")
                    .removeHeader("Range")
                    .build()
            }
        // Only compare equivalent copies provided for this exact version. Do not
        // race a resume, a header-bound URL or a package without a usable digest.
        val winner = if (canSegment && requests.size > 1 && extraHeaders.isEmpty() &&
            !part.exists() && expectedSize >= MIN_MIRROR_BYTES && version.hasDigest()
        ) selectMirror(task, requests, expectedSize) else null

        var lastError: IOException? = null
        val ordered = requests.sortedByDescending { it == winner?.request }
        for ((index, request) in ordered.withIndex()) {
            task.checkActive()
            if (index > 0) {
                discardSegments(part, metadata)
                deleteIfPresent(part)
            }
            try {
                val probe = when {
                    winner?.request == request -> winner.ranges
                    canSegment && (part.length() == 0L || metadata.exists()) ->
                        probe(task, request, part, metadata, expectedSize, onProgress)
                    else -> null
                }
                val completed = when {
                    probe == Probe.Downloaded -> true
                    probe is Probe.Ranges && probe.total >= minSegmentedBytes && probe.total >= 2 &&
                        (expectedSize <= 0 || expectedSize == probe.total) -> try {
                        downloadSegments(task, request, part, metadata, probe, onProgress)
                        true
                    } catch (_: RangeRejectedException) {
                        task.checkActive()
                        false
                    }
                    else -> false
                }
                if (!completed) {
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

    private sealed interface Probe {
        data object Downloaded : Probe
        class Ranges(
            val total: Long,
            val etag: String?,
            val protocol: Protocol,
            val prefix: ByteArray? = null,
        ) : Probe
    }

    private class Mirror(val request: Request, val ranges: Probe.Ranges)

    private fun RemotePackageVersion.hasDigest(): Boolean =
        (fileSha1?.length == 40 && fileSha1.matches(HEX_DIGEST)) ||
            (fileMd5?.length == 32 && fileMd5.matches(HEX_DIGEST))

    private suspend fun selectMirror(task: DownloadTask, requests: List<Request>, total: Long): Mirror? =
        withTimeoutOrNull(MIRROR_TIMEOUT_MS) {
            val results = Channel<Mirror?>(requests.size)
            val jobs = requests.map { request ->
                launch {
                    var result: Mirror? = null
                    try {
                        result = sampleMirror(task, request, total)
                    } finally {
                        results.trySend(result)
                    }
                }
            }
            repeat(requests.size) {
                val result = results.receive()
                task.checkActive()
                if (result != null) {
                    jobs.forEach { it.cancel() }
                    return@withTimeoutOrNull result
                }
            }
            null
        }

    private suspend fun sampleMirror(task: DownloadTask, request: Request, total: Long): Mirror? = try {
        val end = SAMPLE_BYTES - 1
        task.request(request.withRange("0-$end")) { response ->
            if (response.code != 206 || response.contentRange() != ContentRange(0, end, total)) {
                return@request null
            }
            // Measure delivery of actual bytes, not just the time to response headers.
            val prefix = response.body?.source()?.readByteArray(SAMPLE_BYTES) ?: return@request null
            if (!prefix.copyOf(ZIP_MAGIC.size).contentEquals(ZIP_MAGIC)) return@request null
            Mirror(request, Probe.Ranges(total, response.strongEtag(), response.protocol, prefix))
        }
    } catch (_: IOException) {
        null
    }

    private suspend fun probe(
        task: DownloadTask,
        request: Request,
        part: File,
        metadata: File,
        expectedSize: Long,
        onProgress: (Progress) -> Unit,
    ): Probe? = try {
        task.request(request.withRange("0-0")) { response ->
            when (response.code) {
                200 -> {
                    // A server ignoring Range has already started the full transfer.
                    discardSegments(part, metadata)
                    writeSingle(task, response, part, 0, expectedSize, onProgress)
                    Probe.Downloaded
                }
                206 -> response.contentRange()?.takeIf { it.start == 0L && it.end == 0L }
                    ?.let { Probe.Ranges(it.total, response.strongEtag(), response.protocol) }
                else -> null
            }
        }
    } catch (_: IOException) {
        task.checkActive()
        coroutineContext.ensureActive()
        null
    }

    private suspend fun downloadSegments(
        task: DownloadTask,
        request: Request,
        part: File,
        metadata: File,
        probe: Probe.Ranges,
        onProgress: (Progress) -> Unit,
    ) = coroutineScope {
        val plan = SegmentPlan(part, metadata, probe.total, probe.etag, defaultMaxThreads, probe.prefix)
        val progress = ProgressMeter(plan.initialBytes, plan.total, plan.workerCount, onProgress)
        progress.report()
        val validated = plan.etag?.let { request.newBuilder().header("If-Range", it).build() } ?: request
        val splitPool = probe.protocol == Protocol.HTTP_2 && plan.total >= SECOND_POOL_BYTES
        repeat(plan.workerCount) { index ->
            launch {
                val secondary = splitPool && index % 2 == 1
                val buffer = ByteArray(BUFFER_SIZE)
                RandomAccessFile(part, "rw").use { output ->
                    while (true) {
                        val segment = plan.next() ?: break
                        retryNetwork(task) { attempt ->
                            val start = segment.start + segment.done
                            // A proxy or origin may allow only the original connection.
                            val range = validated.withRange("$start-${segment.end}")
                            task.request(range, secondary = secondary && attempt == 0) { response ->
                                writeSegment(task, response, plan, segment, output, buffer, progress)
                            }
                        }
                    }
                }
                progress.finishThread()
            }
        }
    }

    private fun writeSegment(
        task: DownloadTask,
        response: Response,
        plan: SegmentPlan,
        segment: SegmentPlan.Segment,
        output: RandomAccessFile,
        buffer: ByteArray,
        progress: ProgressMeter,
    ) {
        val start = segment.start + segment.done
        val body = response.body ?: throw InstallerException("服务器返回空内容")
        val length = body.contentLength()
        val etag = response.header("ETag")
        if (response.code != 206 || response.contentRange() != ContentRange(start, segment.end, plan.total) ||
            (length >= 0 && length != segment.end - start + 1) ||
            (plan.etag != null && etag != null && etag != plan.etag)
        ) throw RangeRejectedException()

        output.seek(start)
        val finalCheckpoint: Result<Unit>
        try {
            copyBody(task, body.byteStream(), output, buffer, progress, segment.end + 1) {
                val written = output.filePointer - segment.start
                if (written < segment.length && written - segment.done >= CHECKPOINT_BYTES) {
                    plan.advance(segment, written)
                }
            }
        } finally {
            // Preserve the network failure if saving the checkpoint also fails.
            finalCheckpoint = runCatching {
                output.fd.sync()
                plan.advance(segment, output.filePointer - segment.start, sync = true)
            }
        }
        finalCheckpoint.getOrThrow()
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
                writeSingle(task, response, part, offset, expectedSize, onProgress)
                false
            }
            if (!restart) return
            offset = 0
        }
    }

    private fun writeSingle(
        task: DownloadTask,
        response: Response,
        part: File,
        offset: Long,
        expectedSize: Long,
        onProgress: (Progress) -> Unit,
    ) {
        if (!response.isSuccessful) throw HttpStatusException(response.code)
        val range = response.contentRange()
        val start = if (response.code == 206) offset else 0
        val invalidRange = if (range == null) {
            response.code == 206 && (start == 0L || expectedSize <= 0 || response.header("Content-Range") != null)
        } else range.start != start || range.end != range.total - 1 || (expectedSize > 0 && range.total != expectedSize)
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
            copyBody(task, body.byteStream(), output, ByteArray(BUFFER_SIZE), progress)
            if (total > 0 && output.length() != total) throw InstallerException("下载长度与预期不符")
        }
        progress.finishThread()
    }

    // OkHttp can return small reads. Batch disk writes, but flush the final partial
    // buffer on disconnect/cancellation so the next request resumes at the right byte.
    private inline fun copyBody(
        task: DownloadTask,
        input: InputStream,
        output: RandomAccessFile,
        buffer: ByteArray,
        progress: ProgressMeter,
        endExclusive: Long? = null,
        afterWrite: () -> Unit = {},
    ) {
        var remaining = endExclusive?.minus(output.filePointer) ?: Long.MAX_VALUE
        while (remaining > 0) {
            val limit = minOf(remaining, buffer.size.toLong()).toInt()
            var buffered = 0
            try {
                while (buffered < limit) {
                    task.checkActive()
                    val count = input.read(buffer, buffered, limit - buffered)
                    if (count < 0) {
                        if (endExclusive != null) throw InstallerException("分片响应提前结束")
                        return
                    }
                    buffered += count
                    remaining -= count
                    progress.add(count)
                }
            } finally {
                if (buffered > 0) output.write(buffer, 0, buffered)
            }
            afterWrite()
        }
    }

    private suspend fun retryNetwork(task: DownloadTask, action: suspend (attempt: Int) -> Unit) {
        repeat(MAX_NETWORK_ATTEMPTS) { attempt ->
            task.checkActive()
            try {
                action(attempt)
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
        private val secondClient by lazy { client.newBuilder().connectionPool(secondPool).build() }

        fun checkActive() {
            if (activeCalls[key] !== calls) throw CancellationException("下载已取消")
        }

        suspend fun <T> request(request: Request, secondary: Boolean = false, consume: (Response) -> T): T {
            coroutineContext.ensureActive()
            val call = synchronized(taskLock) {
                checkActive()
                (if (secondary) secondClient else client).newCall(request).also { calls.add(it) }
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

    private fun Response.strongEtag(): String? = header("ETag")?.takeIf {
        it.length in 2..512 && it.first() == '"' && it.last() == '"' && it.all { char -> char in '!'..'~' }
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
        private const val MIN_MIRROR_BYTES = 1024L * 1024
        private const val SAMPLE_BYTES = 64L * 1024
        private const val MIRROR_TIMEOUT_MS = 4_000L
        private const val SECOND_POOL_BYTES = 32L * 1024 * 1024
        private const val BUFFER_SIZE = 128 * 1024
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

        internal fun replaceFile(from: File, to: File) {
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
