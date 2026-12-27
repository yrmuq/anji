package com.yrmuq.anji.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed interface UpdateCheckResult {
    data object Unavailable : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class UpdateAvailable(
        val latestVersion: String,
        val releasesUrl: String,
    ) : UpdateCheckResult
}

/**
 * Checks whether a newer published GitHub release exists for yrmuq/anji.
 * Only a successful comparison can confirm the installed version.
 */
object UpdateChecker {
    const val RELEASES_PAGE_URL = "https://github.com/yrmuq/anji/releases"
    private const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/yrmuq/anji/releases/latest"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private var cached: Pair<String, UpdateCheckResult>? = null
    private var validUntil = 0L

    @Synchronized
    fun checkLatestRelease(currentVersion: String): UpdateCheckResult {
        cached?.let { (version, result) ->
            if (version == currentVersion && System.nanoTime() < validUntil) return result
        }
        val result = fetch(currentVersion)
        cached = currentVersion to result
        validUntil = System.nanoTime() + TimeUnit.MINUTES.toNanos(if (result == UpdateCheckResult.Unavailable) 1 else 15)
        return result
    }

    private fun fetch(currentVersion: String): UpdateCheckResult {
        return try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Anji-Android/$currentVersion")
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return UpdateCheckResult.Unavailable
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return UpdateCheckResult.Unavailable
                val json = JSONObject(body)
                if (json.optBoolean("draft", false)) return UpdateCheckResult.Unavailable
                val tag = json.optString("tag_name", "").trim()
                if (parseSemVer(tag) == null || parseSemVer(currentVersion) == null) return UpdateCheckResult.Unavailable
                if (isRemoteNewer(currentVersion, tag)) {
                    UpdateCheckResult.UpdateAvailable(
                        latestVersion = normalizeVersion(tag),
                        releasesUrl = RELEASES_PAGE_URL,
                    )
                } else {
                    UpdateCheckResult.UpToDate
                }
            }
        } catch (_: Exception) {
            UpdateCheckResult.Unavailable
        }
    }

    fun normalizeVersion(raw: String): String {
        val trimmed = raw.trim().removePrefix("v").removePrefix("V")
        return if (trimmed.contains("-dev.") && trimmed.endsWith("-dev")) {
            trimmed.removeSuffix("-dev")
        } else {
            trimmed
        }
    }

    fun isRemoteNewer(currentRaw: String, remoteRaw: String): Boolean {
        val cur = parseSemVer(currentRaw) ?: return false
        val rem = parseSemVer(remoteRaw) ?: return false

        if (rem.major != cur.major) return rem.major > cur.major
        if (rem.minor != cur.minor) return rem.minor > cur.minor
        if (rem.patch != cur.patch) return rem.patch > cur.patch

        // A dev build is based on the already published X.Y.Z.
        if (cur.preRelease != null && rem.preRelease == null) {
            return cur.preRelease.substringBefore('.') != "dev"
        }
        if (cur.preRelease == null && rem.preRelease != null) return false
        if (cur.preRelease == null && rem.preRelease == null) return false

        return comparePreRelease(rem.preRelease!!, cur.preRelease!!) > 0
    }

    private data class SemVer(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preRelease: String?,
    )

    private fun parseSemVer(raw: String): SemVer? {
        val clean = normalizeVersion(raw).substringBefore('+')
        if (clean.isEmpty()) return null
        val core = clean.substringBefore('-')
        val pre = if ('-' in clean) clean.substringAfter('-') else null
        val parts = core.split('.')
        if (parts.size != 3 || parts.any { part -> part.any { it !in '0'..'9' } }) return null
        if (pre != null && pre.split('.').any { it.isBlank() }) return null
        val major = parts[0].toIntOrNull() ?: return null
        val minor = parts[1].toIntOrNull() ?: return null
        val patch = parts[2].toIntOrNull() ?: return null
        return SemVer(major, minor, patch, pre)
    }

    private fun comparePreRelease(a: String, b: String): Int {
        val aParts = a.split('.')
        val bParts = b.split('.')
        val max = maxOf(aParts.size, bParts.size)
        for (i in 0 until max) {
            val ap = aParts.getOrNull(i) ?: return -1
            val bp = bParts.getOrNull(i) ?: return 1
            val ai = ap.toIntOrNull()
            val bi = bp.toIntOrNull()
            val cmp = when {
                ai != null && bi != null -> ai.compareTo(bi)
                ai != null -> -1
                bi != null -> 1
                else -> ap.compareTo(bp)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }
}
