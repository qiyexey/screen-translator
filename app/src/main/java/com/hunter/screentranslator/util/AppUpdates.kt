package com.hunter.screentranslator.util

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Manual checks use a dedicated public client without translator credentials or cookies. */
internal object AppUpdates {
    private const val REPO = "qiyexey/screen-translator"
    const val RELEASES = "https://github.com/$REPO/releases"
    private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private val version = Regex("""v?(\d+)\.(\d+)\.(\d+)""")
    private val comparable = Regex(version.pattern + """(?:-(preview|beta|rc)\.?([0-9]+)?)?""", RegexOption.IGNORE_CASE)
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).followRedirects(false).build()
    }

    data class Release(val tag: String, val notes: String, val hasApk: Boolean) {
        val page get() = "$RELEASES/tag/$tag"
        val apk get() = "$RELEASES/download/$tag/screen-translator-$tag.apk"
    }

    fun newer(tag: String, installed: String): Boolean {
        fun parts(s: String): List<Int> {
            val groups = requireNotNull(comparable.matchEntire(s)).groupValues
            val stage = listOf("preview", "beta", "rc", "").indexOf(groups[4].lowercase())
            return groups.slice(1..3).map(String::toInt) + stage + (groups[5].toIntOrNull() ?: 0)
        }
        val local = parts(installed)
        val remote = parts(tag)
        for (i in local.indices) if (remote[i] != local[i]) return remote[i] > local[i]
        return false
    }

    fun check(endpoint: String = LATEST): Release {
        val request = Request.Builder().url(endpoint)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "ScreenTranslator-Android")
            .build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            val json = JSONObject(requireNotNull(response.body).string())
            require(!json.getBoolean("draft") && !json.getBoolean("prerelease"))
            val tag = json.getString("tag_name")
            require(tag.startsWith("v") && version.matches(tag))
            val assets = json.getJSONArray("assets")
            val available = (0 until assets.length()).any { i ->
                val asset = assets.getJSONObject(i)
                asset.optString("name") == "screen-translator-$tag.apk" &&
                    asset.optString("state") == "uploaded" && asset.optLong("size") > 0
            }
            val notes = json.optString("body").replace("\r\n", "\n")
                .substringBefore("\n---\n").replace("**", "")
                .replace(Regex("(?m)^#+ "), "").trim().take(3000)
            return@use Release(tag, notes, available)
        }
    }
}
