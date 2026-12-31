package com.gms.installer

import com.gms.installer.download.ApkDownloadManager
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ApkDownloadManagerTest {
    private lateinit var server: MockWebServer
    private lateinit var dir: File
    @Before fun setup() { server = MockWebServer(); server.start(); dir = Files.createTempDirectory("download-test").toFile() }
    @After fun tearDown() { server.shutdown(); dir.deleteRecursively() }

    @Test fun downloadsValidZipAndVerifiesSha1() = runTest {
        val bytes = apkBytes(100); server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val file = manager().download(remote(bytes, sha1(bytes)))
        assertArrayEquals(bytes, file.readBytes()); assertTrue(file.extension == "apk")
    }

    @Test fun rejectsHtmlAndBadSha1() = runTest {
        server.enqueue(MockResponse().setBody("<html>wrong</html>"))
        try { manager().download(remote("<html>wrong</html>".toByteArray(), null)); throw AssertionError("应拒绝 HTML") } catch (_: IOException) {}
        val bytes = apkBytes(); server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        try { manager().download(remote(bytes, "0000000000000000000000000000000000000000", 2)); throw AssertionError("应拒绝 SHA-1") } catch (_: IOException) {}
    }

    @Test fun resumesPartFileWithRange206() = runTest {
        val bytes = apkBytes(200)
        val version = remote(bytes, sha1(bytes), 3)
        val part = File(dir, "com.test_3_${sha1(bytes).take(8)}.apk.part")
        part.writeBytes(bytes.copyOfRange(0, 40))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertEquals("bytes=40-", request.getHeader("Range"))
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 40-${bytes.lastIndex}/${bytes.size}").setBody(Buffer().write(bytes, 40, bytes.size - 40))
            }
        }
        val downloaded = manager().download(version)
        assertArrayEquals(bytes, downloaded.readBytes())
    }

    @Test fun range416DeletesPartAndRetriesFromZero() = runTest {
        val bytes = apkBytes(180)
        val hash = sha1(bytes)
        val version = remote(bytes, hash, 4)
        File(dir, "com.test_4_${hash.take(8)}.apk.part").writeBytes(bytes.copyOfRange(0, 50))
        val calls = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (calls.getAndIncrement()) {
                0 -> MockResponse().setResponseCode(416)
                else -> MockResponse().setBody(Buffer().write(bytes))
            }
        }

        val downloaded = manager().download(version)

        assertArrayEquals(bytes, downloaded.readBytes())
        assertEquals("bytes=50-", server.takeRequest().getHeader("Range"))
        val restarted = server.takeRequest()
        assertEquals(null, restarted.getHeader("Range"))
        assertEquals("Dalvik/2.1.0 (Linux; U; Android 15; Pixel 9)", restarted.getHeader("User-Agent"))
    }

    @Test fun transientDisconnectRetriesUsingPartialFile() = runTest {
        val bytes = apkBytes(8_192)
        val calls = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (calls.getAndIncrement() == 0) {
                    return MockResponse().setBody(Buffer().write(bytes))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                val offset = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                return MockResponse()
                    .setResponseCode(if (offset > 0) 206 else 200)
                    .setBody(Buffer().write(bytes, offset, bytes.size - offset))
            }
        }

        val downloaded = manager().download(remote(bytes, sha1(bytes), 5))

        assertArrayEquals(bytes, downloaded.readBytes())
        assertTrue(calls.get() >= 2)
    }

    @Test fun cacheHitReportsCompletedProgress() = runTest {
        val bytes = apkBytes(120)
        val version = remote(bytes, sha1(bytes), 6)
        val downloadManager = manager()
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        downloadManager.download(version)
        val progress = mutableListOf<ApkDownloadManager.Progress>()

        downloadManager.download(version) { progress += it }

        assertEquals(1, progress.size)
        assertEquals(bytes.size.toLong(), progress.single().bytesRead)
        assertEquals(bytes.size.toLong(), progress.single().totalBytes)
        assertEquals(0, progress.single().speedBytesPerSec)
        assertEquals(1, server.requestCount)
    }

    @Test fun verifiesMd5AndForwardsReferer() = runTest {
        val bytes = apkBytes(140)
        val md5 = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val version = remote(bytes, null, 7).copy(fileMd5 = md5)
        val file = manager().download(version, extraHeaders = mapOf("Referer" to "https://www.apkmirror.com/download/?key=x"))
        assertArrayEquals(bytes, file.readBytes())
        assertEquals("https://www.apkmirror.com/download/?key=x", server.takeRequest().getHeader("Referer"))
    }

    @Test fun rejectsWrongMd5() = runTest {
        val bytes = apkBytes(40)
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        try {
            manager().download(remote(bytes, null, 8).copy(fileMd5 = "00000000000000000000000000000000"))
            throw AssertionError("应拒绝错误 MD5")
        } catch (_: IOException) {}
    }

    @Test fun downloadsFourRangesConcurrentlyAndValidatesTheMergedFile() = runTest {
        val bytes = apkBytes(8_191)
        val arrivals = CountDownLatch(4)
        serve { request ->
            val range = request.getHeader("Range")
            if (range != "bytes=0-0") {
                arrivals.countDown()
                if (!arrivals.await(5, TimeUnit.SECONDS)) return@serve MockResponse().setResponseCode(500)
            }
            ranged(bytes, range)
        }
        val progress = mutableListOf<ApkDownloadManager.Progress>()
        val file = manager(minBytes = 1024).download(
            remote(bytes, sha1(bytes)).copy(fileSizeBytes = 0),
            extraHeaders = mapOf("Referer" to "https://example.test/apk"),
        ) { progress += it }

        assertArrayEquals(bytes, file.readBytes())
        val requests = List(5) { server.takeRequest(1, TimeUnit.SECONDS)!! }
        assertEquals("bytes=0-0", requests.first().getHeader("Range"))
        assertEquals(
            setOf("bytes=0-2048", "bytes=2049-4097", "bytes=4098-6146", "bytes=6147-8194"),
            requests.drop(1).map { it.getHeader("Range") }.toSet(),
        )
        assertTrue(requests.all { it.getHeader("Referer") == "https://example.test/apk" })
        assertEquals(4, progress.first().activeThreads)
        assertEquals(bytes.size.toLong(), progress.last().bytesRead)
        assertEquals(listOf(file), dir.listFiles()!!.toList())
    }

    @Test fun consumesFullResponseWhenProbeReturns200WithoutRequestingAgain() = runTest {
        val bytes = apkBytes(4_096)
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val progress = mutableListOf<ApkDownloadManager.Progress>()

        val file = manager(minBytes = 1024).download(remote(bytes, sha1(bytes))) { progress += it }

        assertArrayEquals(bytes, file.readBytes())
        assertEquals("bytes=0-0", server.takeRequest().getHeader("Range"))
        assertEquals(1, server.requestCount)
        assertTrue(progress.all { it.activeThreads == 1 })
    }

    @Test fun fallsBackFrom429AndCancelsBlockedSiblingRanges() = runTest {
        val bytes = apkBytes(4_092)
        val arrivals = CountDownLatch(3)
        val fullRequests = AtomicInteger()
        serve { request ->
            when (val range = request.getHeader("Range")) {
                null -> {
                    fullRequests.incrementAndGet()
                    MockResponse().setBody(Buffer().write(bytes))
                }
                "bytes=0-0" -> ranged(bytes, range)
                "bytes=0-1023" -> {
                    if (!arrivals.await(5, TimeUnit.SECONDS)) return@serve MockResponse().setResponseCode(500)
                    MockResponse().setResponseCode(429)
                }
                else -> {
                    arrivals.countDown()
                    MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                }
            }
        }
        val progress = mutableListOf<ApkDownloadManager.Progress>()

        val file = manager(minBytes = 1024).download(remote(bytes, sha1(bytes))) { progress += it }

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(1, fullRequests.get())
        assertEquals(4, progress.first().activeThreads)
        assertTrue(progress.drop(1).all { it.activeThreads == 1 })
        assertEquals(listOf(file), dir.listFiles()!!.toList())
    }

    @Test fun resumesPersistentMetadataAfterCancellation() = runTest {
        val bytes = apkBytes(4_092)
        val version = remote(bytes, sha1(bytes), 9)
        val downloadManager = manager(minBytes = 1024, threads = 2)
        val partiallyDownloaded = CompletableDeferred<Unit>()
        serve { request ->
            when (val range = request.getHeader("Range")) {
                "bytes=2048-4095" -> ranged(bytes, range).throttleBody(256, 200, TimeUnit.MILLISECONDS)
                else -> ranged(bytes, range)
            }
        }
        val first = async {
            downloadManager.download(version) {
                if (it.bytesRead in 2049L..4095L && it.activeThreads == 1) partiallyDownloaded.complete(Unit)
            }
        }
        partiallyDownloaded.await()
        downloadManager.cancel(version.packageName)
        first.join()
        assertTrue(first.isCancelled)
        val metadata = dir.listFiles()!!.single { it.name.endsWith(".part.meta") }
        val segments = JSONObject(metadata.readText()).getJSONArray("segments")
        assertEquals(2048L, segments.getJSONArray(0).getLong(2))
        val savedBytes = segments.getJSONArray(1).getLong(2)
        assertTrue(savedBytes in 1L..2047L)
        val part = dir.listFiles()!!.single { it.name.endsWith(".part") }
        RandomAccessFile(part, "r").use {
            assertEquals(bytes.size.toLong(), it.length())
            assertArrayEquals(bytes.copyOf(2048), ByteArray(2048).also(it::readFully))
        }
        val previousCount = server.requestCount
        serve { request -> ranged(bytes, request.getHeader("Range")) }

        val resumed = manager(minBytes = 1024, threads = 2).download(version)

        assertArrayEquals(bytes, resumed.readBytes())
        assertEquals(previousCount + 2, server.requestCount)
        val ranges = List(server.requestCount) { server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("Range") }
        assertEquals(listOf("bytes=0-0", "bytes=${2048 + savedBytes}-4095"), ranges.drop(previousCount))
        assertFalse(part.exists())
        assertEquals(listOf(resumed), dir.listFiles()!!.toList())
    }

    @Test fun largeDownloadQueuesMoreRangesThanWorkersWithoutWaitingForTheSlowest() = runTest {
        val bytes = apkBytes(32 * 1024 * 1024 - 4)
        for (i in 1 until 32) bytes[i * 1024 * 1024] = i.toByte()
        val firstWave = CountDownLatch(8)
        val nextWave = CountDownLatch(1)
        val requests = AtomicInteger()
        serve { request ->
            val range = request.getHeader("Range")
            if (range != "bytes=0-0") {
                if (requests.incrementAndGet() > 8) nextWave.countDown()
                firstWave.countDown()
                if (!firstWave.await(5, TimeUnit.SECONDS) ||
                    (range?.startsWith("bytes=0-") == true && !nextWave.await(5, TimeUnit.SECONDS))
                ) return@serve MockResponse().setResponseCode(500)
            }
            ranged(bytes, range)
        }
        val progress = mutableListOf<ApkDownloadManager.Progress>()
        val file = ApkDownloadManager(dir).download(remote(bytes, sha1(bytes))) { progress += it }

        assertEquals(8, progress.first().activeThreads)
        assertTrue(progress.all { it.activeThreads in 1..8 })
        assertTrue(requests.get() > 8)
        assertEquals(bytes.size.toLong(), progress.last().bytesRead)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun interruptedRangeRetriesOnlyTheUnwrittenSuffixOfItsBuffer() = runTest {
        val bytes = apkBytes(256 * 1024 - 4)
        val disconnects = AtomicInteger()
        serve { request ->
            val range = request.getHeader("Range")
            val response = ranged(bytes, range)
            if (range == "bytes=0-65535" && disconnects.getAndIncrement() == 0) {
                response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            } else response
        }

        val file = manager(minBytes = 1024).download(remote(bytes, sha1(bytes)))

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(6, server.requestCount)
        val ranges = List(server.requestCount) { server.takeRequest().getHeader("Range")!! }
        val retry = ranges.single { it.endsWith("-65535") && it != "bytes=0-65535" }
        assertTrue(retry.substringAfter('=').substringBefore('-').toInt() in 1..65535)
    }

    @Test fun changedEtagDiscardsAllSegmentsAndRetriesAsOneStream() = runTest {
        val bytes = apkBytes(4_092)
        val full = AtomicInteger()
        serve { request ->
            when (val range = request.getHeader("Range")) {
                "bytes=0-0" -> ranged(bytes, range).setHeader("ETag", "\"v1\"")
                null -> {
                    full.incrementAndGet()
                    MockResponse().setBody(Buffer().write(bytes))
                }
                else -> ranged(bytes, range).setHeader("ETag", "\"v2\"")
            }
        }

        val file = manager(minBytes = 1024).download(remote(bytes, null))

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(1, full.get())
        val requests = List(server.requestCount) { server.takeRequest() }
        assertTrue(requests.drop(1).dropLast(1).all { it.getHeader("If-Range") == "\"v1\"" })
        assertNull(requests.last().getHeader("If-Range"))
        assertEquals(listOf(file), dir.listFiles()!!.toList())
    }

    @Test fun resumesQueuedSegmentsWithLowerConcurrencyAndSkipsCompletedRanges() = runTest {
        val bytes = apkBytes(4_092)
        val part = File(dir, "com.test_1_nohash.apk.part")
        part.writeBytes(bytes.copyOf(1024).copyOf(bytes.size))
        val entries = List(8) { i -> "[${i * 512},${i * 512 + 511},${if (i < 2) 512 else 0}]" }
        File(part.path + ".meta").writeText("""{"totalBytes":4096,"segments":$entries}""")
        serve { request -> ranged(bytes, request.getHeader("Range")) }
        val progress = mutableListOf<ApkDownloadManager.Progress>()

        val file = manager(minBytes = 1024, threads = 2).download(remote(bytes, null)) { progress += it }

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(1024L, progress.first().bytesRead)
        assertEquals(2, progress.first().activeThreads)
        assertEquals(7, server.requestCount)
    }

    @Test fun verifiedMirrorWinsAfterReadingTheSampleAndReusesItsPrefix() = runTest {
        val bytes = apkBytes(1024 * 1024 - 4)
        val primaryStarted = CountDownLatch(1)
        val sample = "bytes=0-65535"
        serve { request ->
            val range = request.getHeader("Range")
            when {
                request.path == "/file" -> {
                    primaryStarted.countDown()
                    ranged(bytes, range).throttleBody(1024, 200, TimeUnit.MILLISECONDS)
                }
                !primaryStarted.await(2, TimeUnit.SECONDS) -> MockResponse().setResponseCode(500)
                else -> ranged(bytes, range)
            }
        }
        val version = remote(bytes, sha1(bytes)).copy(mirrorUrl = server.url("/mirror").toString())

        val file = manager(minBytes = 1024).download(version)

        assertArrayEquals(bytes, file.readBytes())
        val requests = List(server.requestCount) { server.takeRequest() }
        assertEquals(2, requests.count { it.getHeader("Range") == sample })
        val segments = requests.filterNot { it.getHeader("Range") == sample }
        assertEquals(4, segments.size)
        assertTrue(segments.all { it.path == "/mirror" })
        assertTrue(segments.any { it.getHeader("Range") == "bytes=65536-262143" })
    }

    @Test fun ignoresMirrorWithWrongTotalEvenIfItAnswersFirst() = runTest {
        val bytes = apkBytes(1024 * 1024 - 4)
        serve { request ->
            val response = ranged(bytes, request.getHeader("Range"))
            if (request.path == "/mirror") {
                response.setHeader("Content-Range", "bytes 0-65535/9999999")
            } else {
                response.setHeadersDelay(50, TimeUnit.MILLISECONDS)
            }
        }
        val version = remote(bytes, sha1(bytes)).copy(mirrorUrl = server.url("/mirror").toString())

        assertArrayEquals(bytes, manager(minBytes = 1024).download(version).readBytes())
        val requests = List(server.requestCount) { server.takeRequest() }
        assertEquals(1, requests.count { it.path == "/mirror" })
        assertTrue(requests.none { it.getHeader("Range") == "bytes=0-0" })
    }

    @Test fun cancellingDuringMirrorSelectionStopsBothRequests() = runTest {
        val bytes = apkBytes(1024 * 1024 - 4)
        val reached = CompletableDeferred<Unit>()
        val started = AtomicInteger()
        serve {
            if (started.incrementAndGet() == 2) reached.complete(Unit)
            MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }
        val version = remote(bytes, sha1(bytes)).copy(mirrorUrl = server.url("/mirror").toString())
        val manager = manager(minBytes = 1024)
        val job = async { manager.download(version) }

        reached.await()
        manager.cancel(version.packageName)
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(2, server.requestCount)
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun changedEtagOnResumeRestartsInsteadOfReusingStaleBytes() = runTest {
        val bytes = apkBytes(4_092)
        val part = File(dir, "com.test_1_nohash.apk.part")
        part.writeBytes(ByteArray(bytes.size))
        File(part.path + ".meta").writeText(
            """{"totalBytes":4096,"etag":"\"old\"","segments":[[0,2047,2048],[2048,4095,0]]}""",
        )
        serve { request -> ranged(bytes, request.getHeader("Range")).setHeader("ETag", "\"new\"") }

        val file = manager(minBytes = 1024, threads = 2).download(remote(bytes, null))

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(3, server.requestCount)
    }

    @Test fun disabledParallelModeSkipsAllProbesIncludingMirror() = runTest {
        val bytes = apkBytes(1024 * 1024 - 4)
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val version = remote(bytes, sha1(bytes)).copy(mirrorUrl = server.url("/mirror").toString())
        val manager = manager(minBytes = 1024).apply { parallelEnabled = false }

        assertArrayEquals(bytes, manager.download(version).readBytes())
        assertEquals(1, server.requestCount)
        assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test fun smoothsSpeedAndEstimatesTimeFrom250msSamples() {
        var nanos = 0L
        val reports = mutableListOf<ApkDownloadManager.Progress>()
        val meter = ApkDownloadManager.ProgressMeter(1_000, 10_000, 2, { reports += it }) { nanos }
        meter.report()
        nanos = 249_000_000L
        meter.add(500)
        assertEquals(1, reports.size)
        nanos = 250_000_000L
        meter.add(500)
        assertEquals(4_000L, reports.last().speedBytesPerSec)
        assertEquals(2L, reports.last().etaSeconds)
        nanos = 500_000_000L
        meter.add(250)
        assertEquals(2_950L, reports.last().speedBytesPerSec)
        assertEquals(2L, reports.last().etaSeconds)
        meter.add(7_750)
        meter.finishThread()
        assertEquals(10_000L, reports.last().bytesRead)
        assertNull(reports.last().etaSeconds)
    }

    @Test fun checkpointWriteFailureDoesNotMaskEarlyResponseEnd() = runTest {
        val bytes = apkBytes(4_092)
        val version = remote(bytes, sha1(bytes), 10)
        val downloadManager = manager(minBytes = 1024, threads = 2)
        serve { request ->
            when (val range = request.getHeader("Range")) {
                "bytes=0-0" -> ranged(bytes, range)
                "bytes=0-2047" -> {
                    val checkpoint = dir.listFiles()!!.single { it.name.endsWith(".part.meta") }
                    File(checkpoint.path + ".tmp").mkdir()
                    ranged(bytes, range).setChunkedBody(Buffer().write(bytes, 0, 512), 256)
                }
                else -> MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            }
        }

        val failure = runCatching { downloadManager.download(version) }.exceptionOrNull()

        assertTrue(failure is IOException)
        val rootCause = generateSequence(failure) { it.cause }.lastOrNull()
        assertEquals("分片响应提前结束", rootCause?.message)
        val checkpoint = dir.listFiles()!!.single { it.name.endsWith(".part.meta") }
        assertTrue(File(checkpoint.path + ".tmp").isDirectory)
        val segments = JSONObject(checkpoint.readText()).getJSONArray("segments")
        assertEquals(0L, segments.getJSONArray(0).getLong(2))
    }

    @Test fun cancellingOneTaskLeavesOtherTaskRunningAndCancelAllStopsBoth() = runTest {
        val bytes = apkBytes(4096)
        val blocked = (1..3).associateWith { CompletableDeferred<Unit>() }
        serve { request ->
            val id = request.path!!.removePrefix("/").toInt()
            if (id in blocked) {
                blocked.getValue(id).complete(Unit)
                MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            } else {
                MockResponse().setBody(Buffer().write(bytes)).setBodyDelay(200, TimeUnit.MILLISECONDS)
            }
        }
        val downloadManager = manager()
        fun version(id: Int) = remote(bytes, sha1(bytes), id.toLong()).copy(
            packageName = "com.test.$id",
            downloadUrl = server.url("/$id").toString(),
        )
        val cancelled = async { downloadManager.download(version(1), taskKey = "foreground") }
        val other = async { downloadManager.download(version(4), taskKey = "prefetch") }
        blocked.getValue(1).await()
        downloadManager.cancel("foreground")
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertArrayEquals(bytes, other.await().readBytes())

        val requests = (2..3).map { id -> async { downloadManager.download(version(id)) } }
        blocked.getValue(2).await()
        blocked.getValue(3).await()
        downloadManager.cancel()
        requests.joinAll()
        assertTrue(requests.all { it.isCancelled })
    }

    private fun serve(response: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = response(request)
        }
    }

    private fun ranged(bytes: ByteArray, range: String?): MockResponse {
        val (start, end) = range!!.removePrefix("bytes=").split('-').map(String::toInt)
        return MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
            .setBody(Buffer().write(bytes, start, end - start + 1))
    }

    private fun manager(minBytes: Long = ApkDownloadManager.DEFAULT_MIN_SEGMENTED_BYTES, threads: Int = 4) =
        ApkDownloadManager(dir, OkHttpClient(), minSegmentedBytes = minBytes, defaultMaxThreads = threads)
    private fun remote(bytes: ByteArray, hash: String?, code: Long = 1) = RemotePackageVersion("com.test", "Test", "1", code, bytes.size.toLong(), PackageFileType.APK, server.url("/file").toString(), fileSha1 = hash, source = ApkSourceType.APKPURE)
    private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
}
