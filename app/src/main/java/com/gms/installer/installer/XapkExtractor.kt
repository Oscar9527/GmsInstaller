package com.gms.installer.installer

import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.InstallerException
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

class XapkExtractor {
    fun extract(xapk: File, targetDir: File, device: DeviceProfile): List<File> {
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()
        val root = targetDir.canonicalFile
        ZipFile(xapk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val output = File(root, entry.name).canonicalFile
                if (output.path != root.path && !output.path.startsWith(root.path + File.separator)) {
                    targetDir.deleteRecursively()
                    throw SecurityException("XAPK 包含危险路径：${entry.name}")
                }
                if (entry.isDirectory) output.mkdirs() else {
                    output.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input -> output.outputStream().use(input::copyTo) }
                }
            }
        }
        val manifestFiles = manifestApks(File(targetDir, "manifest.json"), targetDir)
        val candidates = (manifestFiles.ifEmpty {
            targetDir.walkTopDown().filter { it.isFile && it.extension.equals("apk", true) }.toList()
                .sortedWith(compareBy<File> { fallbackBaseRank(it) }.thenBy { it.name })
        })
            .distinctBy { it.canonicalPath }
        if (candidates.isEmpty()) throw InstallerException("XAPK 中没有 APK 文件")
        return filterAbi(candidates, device.supportedAbis)
            .sortedWith(compareBy<File> { fallbackBaseRank(it) }.thenBy { candidates.indexOf(it) })
    }

    private fun manifestApks(manifest: File, root: File): List<File> {
        if (!manifest.isFile) return emptyList()
        val rootCanonical = root.canonicalFile
        val json = runCatching { JSONObject(manifest.readText()) }.getOrElse { return emptyList() }
        val packageName = json.optString("package_name")
        val array = json.optJSONArray("split_apks") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.opt(index)
                val name = when (item) { is String -> item; is JSONObject -> item.optString("file").ifBlank { item.optString("name") }; else -> "" }
                if (name.isBlank()) continue
                val file = File(rootCanonical, name).canonicalFile
                if (file.path != rootCanonical.path && !file.path.startsWith(rootCanonical.path + File.separator)) {
                    throw SecurityException("manifest.json 包含危险路径：$name")
                }
                if (file.isFile) {
                    val isBase = item is JSONObject && item.optString("id").equals("base", true) ||
                        file.name.equals("base.apk", true) ||
                        packageName.isNotBlank() && file.name.equals("$packageName.apk", true)
                    add(ManifestApk(file, isBase, index))
                }
            }
        }.sortedWith(compareBy<ManifestApk> { !it.isBase }.thenBy { it.index }).map { it.file }
    }

    private fun filterAbi(files: List<File>, supportedAbis: List<String>): List<File> {
        val normalized = supportedAbis.map { it.lowercase().replace('-', '_') }
        val markers = linkedMapOf(
            "arm64_v8a" to listOf("arm64_v8a", "arm64-v8a"),
            "armeabi_v7a" to listOf("armeabi_v7a", "armeabi-v7a"),
            "x86_64" to listOf("x86_64", "x86-64"),
            "x86" to listOf("split_config.x86.apk", "config.x86.apk", "_x86."),
        )
        val fileAbis = files.associateWith { file ->
            val name = file.name.lowercase()
            markers.entries.firstOrNull { (_, patterns) -> patterns.any(name::contains) }?.key
        }
        val available = fileAbis.values.filterNotNull().toSet()
        val bestAbi = normalized.firstOrNull { it in available }
        return files.filter { file -> fileAbis[file] == null || fileAbis[file] == bestAbi }
    }

    private fun fallbackBaseRank(file: File): Int = when {
        file.name.equals("base.apk", true) -> 0
        !file.name.startsWith("config.", true) && !file.name.startsWith("split_config.", true) -> 1
        else -> 2
    }

    private data class ManifestApk(val file: File, val isBase: Boolean, val index: Int)
}
