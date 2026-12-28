package com.billmongan.herdrdroid.update

import org.json.JSONObject

/**
 * 2.3.10: the update metadata a release carries beside its APK, as its own asset
 * (`HerdrDroid-<version>-updates.json`). It is the only place the patch sizes, hashes and the
 * decoder window live, so a release body edit can never change what the app reconstructs.
 */
data class UpdatePatch(
    val from: AppVersion,
    val to: AppVersion,
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String,
    val sourceSize: Long,
    val sourceSha256: String,
    val targetSize: Long,
    val targetSha256: String,
    val window: Long,
)

data class UpdateMetadata(
    val version: AppVersion,
    val apkName: String,
    val apkSize: Long,
    val apkSha256: String,
    val patches: List<UpdatePatch>,
)

/** Reads the metadata asset. Returns null when anything is missing or malformed: the app then falls
 * back to the full APK rather than guessing. */
fun parseUpdateMetadata(json: String): UpdateMetadata? {
    return try {
        val o = JSONObject(json)
        val version = AppVersion.parse(o.optString("version", "")) ?: return null
        val apk = o.optJSONObject("apk") ?: return null
        val apkName = apk.optString("name", "")
        val apkSize = apk.optLong("size", -1L)
        val apkSha256 = apk.optString("sha256", "")
        if (apkName.isEmpty() || apkSize <= 0 || !isSha256(apkSha256)) return null
        val patches = mutableListOf<UpdatePatch>()
        val arr = o.optJSONArray("patches") ?: return UpdateMetadata(version, apkName, apkSize, apkSha256, emptyList())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: return null
            val from = AppVersion.parse(p.optString("from", "")) ?: return null
            val to = AppVersion.parse(p.optString("to", "")) ?: return null
            val name = p.optString("name", "")
            val url = p.optString("url", "")
            val size = p.optLong("size", -1L)
            val sha256 = p.optString("sha256", "")
            val sourceSize = p.optLong("sourceSize", -1L)
            val sourceSha256 = p.optString("sourceSha256", "")
            val targetSize = p.optLong("targetSize", -1L)
            val targetSha256 = p.optString("targetSha256", "")
            val window = p.optLong("window", -1L)
            if (name.isEmpty() || name != url.substringAfterLast('/') ||
                name.contains('/') || name.contains('\\') || name == "." || name == ".." ||
                !url.startsWith(RELEASE_DOWNLOAD_PREFIX) || size <= 0 ||
                !isSha256(sha256) || sourceSize <= 0 || !isSha256(sourceSha256) ||
                targetSize <= 0 || !isSha256(targetSha256) || window < 0
            ) return null
            patches += UpdatePatch(from, to, name, url, size, sha256, sourceSize, sourceSha256, targetSize, targetSha256, window)
        }
        UpdateMetadata(version, apkName, apkSize, apkSha256, patches)
    } catch (e: Exception) {
        null
    }
}

private fun isSha256(s: String) = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }
