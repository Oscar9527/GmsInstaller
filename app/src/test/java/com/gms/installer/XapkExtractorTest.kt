package com.gms.installer

import com.gms.installer.installer.XapkExtractor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class XapkExtractorTest {
    @Test fun extractsAndFiltersConflictingAbiSplits() {
        val root = Files.createTempDirectory("xapk-test").toFile()
        val xapk = File(root, "sample.xapk")
        zip(xapk, mapOf("base.apk" to apkBytes(), "config.arm64_v8a.apk" to apkBytes(), "config.x86.apk" to apkBytes(), "config.zh.apk" to apkBytes(), "manifest.json" to """{"split_apks":["base.apk","config.arm64_v8a.apk","config.x86.apk","config.zh.apk"]}""".toByteArray()))
        val files = XapkExtractor().extract(xapk, File(root, "out"), device("arm64-v8a"))
        assertTrue(files.any { it.name == "base.apk" }); assertTrue(files.any { it.name == "config.arm64_v8a.apk" }); assertTrue(files.any { it.name == "config.zh.apk" })
        assertFalse(files.any { it.name == "config.x86.apk" })
        root.deleteRecursively()
    }

    @Test fun packageNamedBaseIsFirstAndOnlyBestAbiIsKept() {
        val root = Files.createTempDirectory("xapk-abi").toFile()
        val xapk = File(root, "sample.xapk")
        zip(xapk, mapOf(
            "com.google.android.gms.apk" to apkBytes(),
            "config.arm64_v8a.apk" to apkBytes(),
            "config.armeabi_v7a.apk" to apkBytes(),
            "config.x86.apk" to apkBytes(),
            "manifest.json" to """{"package_name":"com.google.android.gms","split_apks":[
                {"file":"config.armeabi_v7a.apk"},{"file":"config.x86.apk"},
                {"file":"com.google.android.gms.apk","id":"base"},{"file":"config.arm64_v8a.apk"}
            ]}""".trimIndent().toByteArray(),
        ))

        val names = XapkExtractor().extract(xapk, File(root, "out"), device("arm64-v8a")).map { it.name }

        assertEquals(listOf("com.google.android.gms.apk", "config.arm64_v8a.apk"), names)
        root.deleteRecursively()
    }

    @Test(expected = SecurityException::class)
    fun rejectsManifestPathTraversal() {
        val root = Files.createTempDirectory("xapk-manifest-slip").toFile()
        val xapk = File(root, "evil.xapk")
        zip(xapk, mapOf("manifest.json" to """{"split_apks":["../outside.apk"]}""".toByteArray()))
        try { XapkExtractor().extract(xapk, File(root, "out"), device()) } finally { root.deleteRecursively() }
    }

    @Test(expected = SecurityException::class)
    fun rejectsZipSlip() {
        val root = Files.createTempDirectory("xapk-slip").toFile()
        val xapk = File(root, "evil.xapk")
        zip(xapk, mapOf("../../evil.apk" to apkBytes()))
        try { XapkExtractor().extract(xapk, File(root, "out"), device()) } finally { root.deleteRecursively() }
    }

    @Test fun apkmKeepsBaseFirstAndSingleBestAbi() {
        val root = Files.createTempDirectory("apkm-test").toFile()
        val apkm = File(root, "sample.apkm")
        zip(apkm, mapOf(
            "info.json" to "{}".toByteArray(), "base.apk" to apkBytes(),
            "split_config.arm64_v8a.apk" to apkBytes(), "split_config.armeabi_v7a.apk" to apkBytes(),
            "split_config.x86_64.apk" to apkBytes(), "split_config.x86.apk" to apkBytes(),
        ))
        val names = XapkExtractor().extract(apkm, File(root, "out"), device("x86_64")).map { it.name }
        assertEquals(listOf("base.apk", "split_config.x86_64.apk"), names)
        root.deleteRecursively()
    }
}

private fun zip(file: File, entries: Map<String, ByteArray>) { ZipOutputStream(file.outputStream()).use { out -> entries.forEach { (name, bytes) -> out.putNextEntry(ZipEntry(name)); out.write(bytes); out.closeEntry() } } }
internal fun apkBytes(extra: Int = 32) = byteArrayOf(0x50, 0x4b, 0x03, 0x04) + ByteArray(extra) { it.toByte() }
