import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.Locale

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.spotless)
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
}

android {
    namespace = "io.github.barybht.unreel"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "io.github.barybht.unreel"
        minSdk = 29
        targetSdk = 37
        versionCode = 2
        versionName = "1.0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        localeFilters += listOf("en")
    }

    fun envOrNull(vararg names: String): String? =
        names.firstNotNullOfOrNull { System.getenv(it)?.takeIf(String::isNotBlank) }

    val keystorePath = envOrNull("SIGNING_KEYSTORE_PATH", "UNREEL_KEYSTORE_PATH")
    val keystorePassword = envOrNull("SIGNING_KEYSTORE_PASSWORD", "UNREEL_KEYSTORE_PASSWORD")
    val keyAliasName = envOrNull("SIGNING_KEY_ALIAS", "UNREEL_KEY_ALIAS")
    val keyPasswordValue = envOrNull("SIGNING_KEY_PASSWORD", "UNREEL_KEY_PASSWORD")
    val hasReleaseSigning =
        keystorePath != null &&
            keystorePassword != null &&
            keyAliasName != null &&
            keyPasswordValue != null

    val debugKeystoreFile = file("${rootDir}/debug.keystore")
    val hasDebugKeystore = debugKeystoreFile.exists()

    if (hasDebugKeystore || hasReleaseSigning) {
        signingConfigs {
            if (hasDebugKeystore) {
                create("debugConfig") {
                    storeFile = debugKeystoreFile
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }
            if (hasReleaseSigning) {
                create("release") {
                    storeFile = file(keystorePath)
                    storePassword = keystorePassword
                    keyAlias = keyAliasName
                    keyPassword = keyPasswordValue
                }
            }
        }
    }

    buildTypes {
        debug {
            isPseudoLocalesEnabled = true
            if (hasDebugKeystore) {
                signingConfig = signingConfigs.getByName("debugConfig")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.version",
                "/DebugProbesKt.bin",
                "/kotlin-tooling-metadata.json",
            )
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = false
        error += setOf(
            "HardcodedText",
            "MissingTranslation",
            "ExtraTranslation",
            "StringFormatInvalid",
            "StringFormatCount",
            "PluralsCandidate",
            "ImpliedQuantity",
        )
        // Dependency updates are tracked via Renovate/Dependabot rather than failing offline lint runs
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

spotless {
    kotlin {
        target("src/**/*.kt")
        ktlint(libs.versions.ktlint.get())
            .editorConfigOverride(
                mapOf(
                    "ktlint_standard_function-naming" to "disabled",
                    "max_line_length" to "120",
                ),
            )
        licenseHeader("// SPDX-License-Identifier: GPL-3.0-or-later\n\n")
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    source.setFrom("src/main/java", "src/test/java", "src/androidTest/java")
}

kover {
    reports {
        filters {
            includes {
                packages(
                    "io.github.barybht.unreel.core",
                    "io.github.barybht.unreel.engine",
                    "io.github.barybht.unreel.encoding",
                    "io.github.barybht.unreel.ui.session",
                )
            }
        }
    }
}

abstract class GenerateThirdPartyLicensesTask : DefaultTask() {
    @get:InputFile
    abstract val catalogFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val outFile = outputDir.file("third_party_licenses.txt").get().asFile
        outFile.parentFile.mkdirs()
        val libraries = listOf(
            "AndroidX Core KTX — Apache-2.0 (https://developer.android.com/jetpack/androidx)",
            "AndroidX Activity Compose — Apache-2.0 (https://developer.android.com/jetpack/androidx)",
            "AndroidX Lifecycle — Apache-2.0 (https://developer.android.com/jetpack/androidx)",
            "AndroidX Jetpack Compose (UI, Foundation, Animation, Material 3) — Apache-2.0 (https://developer.android.com/jetpack/compose)",
            "AndroidX Graphics Shapes — Apache-2.0 (https://developer.android.com/jetpack/androidx)",
            "AndroidX NavigationEvent — Apache-2.0 (https://developer.android.com/jetpack/androidx)",
            "Kotlin Standard Library & Coroutines — Apache-2.0 (https://kotlinlang.org)",
        )
        val content = buildString {
            appendLine("Unreel Third-Party Open Source Notices")
            appendLine("======================================")
            appendLine()
            appendLine("Unreel is licensed under the GNU General Public License v3.0 or later (GPL-3.0-or-later).")
            appendLine("All runtime dependencies are Free and Open Source Software (FOSS) compatible with GPLv3:")
            appendLine()
            libraries.forEach { appendLine("- $it") }
            appendLine()
            appendLine("Apache License 2.0 full text: https://www.apache.org/licenses/LICENSE-2.0")
            appendLine("GNU GPL v3.0 full text: https://www.gnu.org/licenses/gpl-3.0.txt")
        }
        outFile.writeText(content)
    }
}

val generateThirdPartyLicenses = tasks.register<GenerateThirdPartyLicensesTask>("generateThirdPartyLicenses") {
    catalogFile.set(rootProject.file("gradle/libs.versions.toml"))
    outputDir.set(layout.buildDirectory.dir("generated/assets/thirdPartyLicenses"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            generateThirdPartyLicenses,
            GenerateThirdPartyLicensesTask::outputDir,
        )
    }
}

abstract class VerifyCodeRulesTask : DefaultTask() {
    @get:InputDirectory
    abstract val mainSrcDir: DirectoryProperty

    @get:InputFile
    abstract val manifestFile: RegularFileProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val root = mainSrcDir.get().asFile
        val violations = mutableListOf<String>()

        val manifestText = manifestFile.get().asFile.readText()
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        if (manifestText.contains("android.permission.INTERNET")) {
            violations += "AndroidManifest.xml must NEVER declare android.permission.INTERNET"
        }

        val hardcodedPatterns = listOf(
            Regex("""\bText\s*\(\s*""""),
            Regex("""\bcontentDescription\s*=\s*""""),
            Regex("""\btitle\s*=\s*\{\s*Text\s*\(\s*""""),
        )

        val lowerLayerDirs = setOf("core", "engine", "encoding", "storage", "settings")

        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val relPath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            val lines = file.readLines()

            val isLowerLayer = lowerLayerDirs.any { relPath.startsWith("io/github/barybht/unreel/$it/") }
            val isViewModel = file.name.endsWith("ViewModel.kt")
            val isAndroidLogger = file.name == "AndroidLogger.kt"

            lines.forEachIndexed { idx, line ->
                val lineNum = idx + 1
                val trimmed = line.trim()

                if (isLowerLayer && trimmed.startsWith("import androidx.compose.")) {
                    violations += "$relPath:$lineNum lower layer must not import Compose"
                }
                if (isViewModel && trimmed.startsWith("import android.content.Context")) {
                    violations += "$relPath:$lineNum ViewModel must not import android.content.Context"
                }
                if (trimmed.contains("GlobalScope")) {
                    violations += "$relPath:$lineNum GlobalScope is forbidden"
                }
                if (!isAndroidLogger && trimmed.startsWith("import android.util.Log")) {
                    violations += "$relPath:$lineNum android.util.Log is only allowed in AndroidLogger"
                }
                if (!trimmed.startsWith("//") && !trimmed.startsWith("*")) {
                    hardcodedPatterns.forEach { regex ->
                        if (regex.containsMatchIn(line)) {
                            violations += "$relPath:$lineNum possible hardcoded Compose string: $trimmed"
                        }
                    }
                }
            }
        }

        val out = reportFile.get().asFile
        out.parentFile.mkdirs()
        if (violations.isNotEmpty()) {
            out.writeText(violations.joinToString("\n"))
            error("Code rules check failed with ${violations.size} violation(s):\n" + violations.joinToString("\n"))
        } else {
            out.writeText("OK")
        }
    }
}

val verifyCodeRules = tasks.register<VerifyCodeRulesTask>("verifyCodeRules") {
    mainSrcDir.set(layout.projectDirectory.dir("src/main/java"))
    manifestFile.set(layout.projectDirectory.file("src/main/AndroidManifest.xml"))
    reportFile.set(layout.buildDirectory.file("reports/code-rules.txt"))
}

tasks.register("reportReleaseApkSize") {
    group = "verification"
    description = "Prints the release APK size and checks the 5 MB target budget."
    mustRunAfter("assembleRelease")
    doLast {
        val apkDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
        val apkFiles = apkDir.listFiles()?.filter { it.extension == "apk" }.orEmpty()
        val apk = apkFiles.firstOrNull { it.name == "app-release.apk" } ?: apkFiles.firstOrNull()
        if (apk == null) {
            logger.lifecycle("No release APK found in ${apkDir.path}. Run :app:assembleRelease first.")
        } else {
            val sizeBytes = apk.length()
            val sizeMb = sizeBytes / (1024.0 * 1024.0)
            logger.lifecycle(
                String.format(
                    Locale.US,
                    "Release APK: %s — %.2f MB (%d bytes) [target <= 5.00 MB, stretch <= 3.00 MB]",
                    apk.name,
                    sizeMb,
                    sizeBytes,
                ),
            )
            check(sizeBytes <= 5L * 1024L * 1024L) {
                "Release APK size ($sizeBytes bytes) exceeded the 5 MB target budget."
            }
        }
    }
}

tasks.named("check") {
    dependsOn("spotlessCheck", "detekt", verifyCodeRules)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.androidx.navigationevent)
    implementation(libs.androidx.navigationevent.compose)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
