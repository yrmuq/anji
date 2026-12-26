package com.yrmuq.anji.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class UpdateAvailable(
        val latestVersion: String,
        val releasesUrl: String,
    ) : UpdateCheckResult
}

/**
 * Checks whether a newer published GitHub release exists for yrmuq/anji.
 * Stays silent (UpToDate) when offline or when no newer published release exists.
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

    fun checkLatestRelease(currentVersion: String): UpdateCheckResult {
        return try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Anji-Android/$currentVersion")
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return UpdateCheckResult.UpToDate
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return UpdateCheckResult.UpToDate
                val json = JSONObject(body)
                if (json.optBoolean("draft", false)) return UpdateCheckResult.UpToDate
                val tag = json.optString("tag_name", "").trim()
                if (tag.isEmpty()) return UpdateCheckResult.UpToDate
                if (isRemoteNewer(currentVersion, tag)) {
                    val htmlUrl = json.optString("html_url", "").ifBlank { RELEASES_PAGE_URL }
                    UpdateCheckResult.UpdateAvailable(
                        latestVersion = normalizeVersion(tag),
                        releasesUrl = htmlUrl,
                    )
                } else {
                    UpdateCheckResult.UpToDate
                }
            }
        } catch (_: Exception) {
            UpdateCheckResult.UpToDate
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

        // Stable release is newer than a pre-release of the same X.Y.Z
        if (cur.preRelease != null && rem.preRelease == null) return true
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
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        return SemVer(major, minor, patch, pre?.takeIf { it.isNotBlank() })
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
