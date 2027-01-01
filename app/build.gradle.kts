import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    id("com.android.application")
}

val versionFile = rootProject.file("VERSION")
val baseVersion = if (versionFile.exists()) versionFile.readText().trim().ifEmpty { "0.0.0" } else "0.0.0"
val resolvedVersionName = (findProperty("anjiVersionName") as String?) ?: baseVersion
val resolvedVersionCode = (findProperty("anjiVersionCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.yrmuq.anji"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.yrmuq.anji"
        minSdk = 26
        targetSdk = 37
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        create("dev") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            if (!resolvedVersionName.contains("-dev")) {
                versionNameSuffix = "-dev"
            }
            matchingFallbacks += listOf("release", "debug")
        }
    }

    sourceSets.getByName("debug").res.srcDir("src/dev/res")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        val nonRuEmojiResources = buildSet {
            for (dir in listOf("emoji_sources/description", "emoji_sources/keyword")) {
                for (c in 'a'..'z') {
                    if (c != 'r') add("$dir/${c}*.json")
                }
                for (c in 'a'..'z') {
                    if (c != 'u') add("$dir/r${c}*.json")
                }
            }
        }
        resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES") + nonRuEmojiResources
    }

    androidResources {
        noCompress += listOf("dict", "ogg")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")

    implementation("androidx.emoji2:emoji2-bundled:1.7.0")
    implementation("net.fellbaum:jemoji:2.1.0") {
        exclude(group = "tools.jackson.core")
        exclude(group = "com.fasterxml.jackson.core")
        exclude(group = "org.jspecify")
    }
    implementation("net.fellbaum:jemoji-languages:2.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
}

abstract class FetchDictionariesTask : DefaultTask() {
    @get:InputFile
    abstract val manifestFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun fetch() {
        @Suppress("UNCHECKED_CAST")
        val manifest = JsonSlurper().parse(manifestFile.get().asFile) as Map<String, Any>
        val revision = manifest["revision"] as String
        val rawBase = (manifest["rawBaseUrl"] as String).trimEnd('/')
        @Suppress("UNCHECKED_CAST")
        val bundled = manifest["bundled"] as List<Map<String, String>>

        val targetDir = File(outputDir.get().asFile, "dictionaries")
        val stampFile = File(targetDir, ".revision")
        targetDir.mkdirs()

        // Remove any legacy overlay files left in incremental build outputs
        targetDir.listFiles()?.filter { it.name.startsWith("libreoffice_") }?.forEach { it.delete() }

        val stamp = if (stampFile.isFile) stampFile.readLines() else emptyList()
        val cached = if (stamp.firstOrNull() == revision) stamp.drop(1).associate {
            it.substringBefore(' ') to it.substringAfter(' ')
        } else emptyMap()
        val known = (manifest["checksums"] as? Map<*, *>)?.get(revision) as? Map<*, *>
        val nextStamp = StringBuilder().appendLine(revision)
        val pending = mutableListOf<Pair<File, File>>()
        for (entry in bundled) {
            val name = entry.getValue("assetName")
            val target = File(targetDir, name)
            val checksum = known?.get(name) as? String ?: cached[name]
            val hash = if (checksum != null && target.isFile && digest(target.readBytes()) == checksum) {
                checksum
            } else {
                val url = "$rawBase/$revision/${entry.getValue("upstreamPath")}"
                val staged = File(temporaryDir, "$name.part")
                val bytes = download(url, checksum)
                staged.writeBytes(bytes)
                pending.add(staged to target)
                digest(bytes)
            }
            nextStamp.appendLine("$name $hash")
        }
        // Keep the last working pair intact until both downloads have passed validation.
        pending.forEach { (staged, target) ->
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        val stagedStamp = File(temporaryDir, "revision")
        stagedStamp.writeText(nextStamp.toString())
        Files.move(stagedStamp.toPath(), stampFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun download(url: String, checksum: String?): ByteArray {
        for (attempt in 1..3) {
            try {
                logger.lifecycle("Fetching $url (attempt $attempt/3)")
                val connection = URI(url).toURL().openConnection().apply {
                    connectTimeout = 15_000
                    readTimeout = 45_000
                }
                val bytes = connection.getInputStream().use { it.readBytes() }
                val length = connection.contentLengthLong
                check(length < 0 || length == bytes.size.toLong()) { "Incomplete dictionary" }
                val header = ByteBuffer.wrap(bytes)
                check(bytes.size > 1_000_000 && header.int == 0x9bc13afe.toInt() &&
                    header.short.toInt() in setOf(2, 201, 202) && header.getInt(8) in 12..65_536) {
                    "Invalid dictionary header or size"
                }
                if (checksum != null) {
                    check(digest(bytes) == checksum) { "Dictionary checksum mismatch" }
                } else if (length < 0) {
                    // A new Renovate revision may be served without a Content-Length.
                    val second = URI(url).toURL().openConnection().apply {
                        connectTimeout = 15_000
                        readTimeout = 45_000
                    }
                    check(second.getInputStream().use { it.readBytes() }.contentEquals(bytes)) {
                        "Inconsistent downloads"
                    }
                }
                return bytes
            } catch (e: Exception) {
                if (attempt == 3 || Thread.currentThread().isInterrupted) {
                    throw GradleException("Could not fetch dictionary from $url", e)
                }
                logger.warn("Dictionary request failed: ${e.message}. Retrying.")
                Thread.sleep(1000L * attempt)
            }
        }
        error("No dictionary download attempted")
    }
}

val fetchBundledDictionaries = tasks.register<FetchDictionariesTask>("fetchBundledDictionaries") {
    description = "Downloads pinned RU and EN .dict files from dictionaries/manifest.json"
    manifestFile.set(rootProject.layout.projectDirectory.file("dictionaries/manifest.json"))
    outputDir.set(layout.buildDirectory.dir("generated/anji-assets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            fetchBundledDictionaries,
            FetchDictionariesTask::outputDir,
        )
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(fetchBundledDictionaries)
    inputs.dir(fetchBundledDictionaries.flatMap { it.outputDir })
    val qualityDir = layout.buildDirectory.dir("reports/abyss/$name")
    outputs.dir(qualityDir)
    systemProperty("anji.qualityDir", qualityDir.get().asFile.absolutePath)
    systemProperty(
        "anji.dictDir",
        layout.buildDirectory.dir("generated/anji-assets/dictionaries").get().asFile.absolutePath,
    )
}
