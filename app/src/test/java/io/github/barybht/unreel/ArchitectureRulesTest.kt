// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Architecture guardrails enforced on every JVM test run.
 */
class ArchitectureRulesTest {
    private val appRoot: File = locateAppDir()

    @Test
    fun manifestNeverDeclaresInternetPermission() {
        val manifest = File(appRoot, "src/main/AndroidManifest.xml")
            .readText()
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        assertTrue(
            "AndroidManifest.xml must NEVER declare android.permission.INTERNET",
            !manifest.contains("android.permission.INTERNET"),
        )
    }

    @Test
    fun lowerLayersNeverImportCompose() {
        val mainJava = File(appRoot, "src/main/java")
        val restrictedDirs = listOf("core", "engine", "encoding", "storage", "settings")
        val violations = mutableListOf<String>()

        mainJava.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val rel = file.relativeTo(mainJava).path.replace(File.separatorChar, '/')
            if (restrictedDirs.any { rel.startsWith("io/github/barybht/unreel/$it/") }) {
                file.readLines().forEachIndexed { i, line ->
                    if (line.trim().startsWith("import androidx.compose.")) {
                        violations += "$rel:${i + 1} imports Compose"
                    }
                }
            }
        }
        assertTrue("Lower layers imported Compose:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun viewModelsNeverImportAndroidContext() {
        val mainJava = File(appRoot, "src/main/java")
        val violations = mutableListOf<String>()
        mainJava.walkTopDown()
            .filter { it.isFile && it.name.endsWith("ViewModel.kt") }
            .forEach { file ->
                file.readLines().forEachIndexed { i, line ->
                    if (line.trim().startsWith("import android.content.Context")) {
                        violations += "${file.name}:${i + 1} imports android.content.Context"
                    }
                }
            }
        assertTrue("ViewModels imported Context:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun everyMainKotlinFileHasGplSpdxHeaderAndNoGlobalScope() {
        val mainJava = File(appRoot, "src/main/java")
        val violations = mutableListOf<String>()
        mainJava.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val lines = file.readLines()
            if (lines.firstOrNull() != "// SPDX-License-Identifier: GPL-3.0-or-later") {
                violations += "${file.name} missing GPL-3.0-or-later SPDX header"
            }
            if (lines.any { it.contains("GlobalScope") }) {
                violations += "${file.name} uses GlobalScope"
            }
        }
        assertTrue("Code rule violations:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    private fun locateAppDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "src/main/AndroidManifest.xml").exists()) {
            cwd
        } else {
            File(cwd, "app")
        }
    }
}
