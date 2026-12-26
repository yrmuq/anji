import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.URI

plugins {
    id("com.android.application")
}

val versionFile = rootProject.file("VERSION")
val baseVersion = if (versionFile.exists()) versionFile.readText().trim().ifEmpty { "0.0.0" } else "0.0.0"
val resolvedVersionName = (findProperty("anjiVersionName") as String?) ?: baseVersion
val resolvedVersionCode = (findProperty("anjiVersionCode") as String?)?.toIntOrNull() ?: 1

fun resolveSigningFile(envName: String, sharedFallback: String): File? {
    val fromEnv = System.getenv(envName)?.trim()
    if (!fromEnv.isNullOrEmpty()) {
        val f = File(fromEnv)
        if (f.isFile) return f
    }
    val fallback = File(sharedFallback)
    return if (fallback.isFile) fallback else null
}

fun resolveSigningPassword(envName: String, sharedFallback: String): String? {
    val fromEnv = System.getenv(envName)?.trim()
    if (!fromEnv.isNullOrEmpty()) {
        val maybeFile = File(fromEnv)
        return if (maybeFile.isFile) maybeFile.readText().trim() else fromEnv
    }
    val fallback = File(sharedFallback)
    return if (fallback.isFile) fallback.readText().trim() else null
}

val devStoreFile = resolveSigningFile("ANJI_ANDROID_DEV_KEYSTORE", "/shared/private/anji/ANJI_ANDROID_DEV_KEYSTORE")
val devStorePassword = resolveSigningPassword("ANJI_ANDROID_DEV_PASSWORD", "/shared/private/anji/ANJI_ANDROID_DEV_PASSWORD")
val releaseStoreFile = resolveSigningFile("ANJI_ANDROID_RELEASE_KEYSTORE", "/shared/private/anji/ANJI_ANDROID_RELEASE_KEYSTORE")
val releaseStorePassword = resolveSigningPassword("ANJI_ANDROID_RELEASE_PASSWORD", "/shared/private/anji/ANJI_ANDROID_RELEASE_PASSWORD")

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

    signingConfigs {
        if (devStoreFile != null && !devStorePassword.isNullOrEmpty()) {
            create("devSigned") {
                storeFile = devStoreFile
                storePassword = devStorePassword
                keyAlias = "anji-dev"
                keyPassword = devStorePassword
            }
        }
        if (releaseStoreFile != null && !releaseStorePassword.isNullOrEmpty()) {
            create("releaseSigned") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = "anji-release"
                keyPassword = releaseStorePassword
            }
        }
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
            signingConfigs.findByName("releaseSigned")?.let { signingConfig = it }
        }
        create("dev") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            if (!resolvedVersionName.contains("-dev")) {
                versionNameSuffix = "-dev"
            }
            signingConfigs.findByName("devSigned")?.let { signingConfig = it }
            matchingFallbacks += listOf("release", "debug")
        }
    }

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
    testImplementation("org.json:json:20251224")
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

        val currentStamp = if (stampFile.isFile) stampFile.readText().trim() else ""
        val allBaseExist = bundled.all { File(targetDir, it["assetName"]!!).length() > 1024L }
        if (currentStamp == revision && allBaseExist) {
            return
        }

        for (entry in bundled) {
            val assetName = entry["assetName"]!!
            val upstreamPath = entry["upstreamPath"]!!
            val target = File(targetDir, assetName)
            val url = "$rawBase/$revision/$upstreamPath"
            logger.lifecycle("Fetching $assetName from $url")
            val bytes = URI(url).toURL().openStream().use { it.readBytes() }
            if (bytes.size < 16 || bytes[0] != 0x9b.toByte() || bytes[1] != 0xc1.toByte()) {
                throw GradleException("Downloaded dictionary $assetName does not have valid AOSP .dict header")
            }
            target.writeBytes(bytes)
        }

        stampFile.writeText(revision + "\n")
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
    systemProperty(
        "anji.dictDir",
        layout.buildDirectory.dir("generated/anji-assets/dictionaries").get().asFile.absolutePath,
    )
}
