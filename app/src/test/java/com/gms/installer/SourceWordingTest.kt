package com.gms.installer

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SourceWordingTest {
    @Test fun sourceTreeUsesUpdatedNetworkWording() {
        val sourceDir = File("src").takeIf { File(it, "main/AndroidManifest.xml").isFile } ?: File("app/src")
        assertTrue("找不到源代码目录", sourceDir.isDirectory)
        val oldWording = "\u7ffb\u5899"
        val matches = sourceDir.walkTopDown()
            .filter { it.isFile && oldWording in it.readText(Charsets.UTF_8) }
            .map { it.relativeTo(sourceDir).path }
            .toList()
        assertTrue("仍使用旧网络用语的文件：${matches.joinToString()}", matches.isEmpty())
    }
}
