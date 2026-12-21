package eu.kanade.tachiyomi.network

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class NoSourceSpecificNamesInNetworkImageCodeTest {

    @Test
    fun noSourceSpecificNamesInNetworkOrImageCodePaths() {
        val projectRoot = findProjectRoot()
        val roots = listOf(
            projectRoot.resolve("app"),
            projectRoot.resolve("core"),
        )
        val forbidden = listOf("Vortex", "Asura", "Aqua")
        val offenders = mutableListOf<String>()
        for (root in roots) {
            if (!Files.exists(root)) continue
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) }
                    .filter { isSourceFile(it) }
                    .filter { isNetworkOrImageCodePath(it, root) }
                    .forEach { path ->
                        val text = runCatching { path.toFile().readText() }.getOrNull() ?: return@forEach
                        for (word in forbidden) {
                            if (text.contains(word)) {
                                offenders += "${path.toAbsolutePath()}: contains '$word'"
                            }
                        }
                    }
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "Forbidden source-specific names found in network/image code paths:\n" + offenders.joinToString("\n"),
        )
    }

    private fun isSourceFile(path: Path): Boolean {
        val name = path.fileName.toString()
        return name.endsWith(".kt") || name.endsWith(".java")
    }

    private fun isNetworkOrImageCodePath(path: Path, root: Path): Boolean {
        val rel = root.relativize(path).toString().replace('\\', '/').lowercase()
        if (rel.contains("/test/") || rel.contains("/build/")) return false
        if (!rel.contains("/src/")) return false
        return rel.contains("network") || rel.contains("image") || rel.contains("coil") || rel.contains("cover")
    }

    private fun findProjectRoot(): Path {
        var dir = File(System.getProperty("user.dir")).toPath()
        while (dir.parent != null) {
            if (Files.exists(dir.resolve("settings.gradle.kts"))) return dir
            dir = dir.parent
        }
        return File(System.getProperty("user.dir")).toPath().parent
    }
}
