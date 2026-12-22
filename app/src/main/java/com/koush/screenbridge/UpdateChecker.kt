package com.koush.screenbridge

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class UpdateInfo(
    val latestTag: String,
    val apkUrl: String,
    val releaseUrl: String,
    val notes: String
)

object UpdateChecker {
    private const val REPO_LATEST_API =
        "https://api.github.com/repos/koushik4475/ScreenBridgeAgent/releases/latest"
    private const val PREFS = "screenbridge_update_prefs"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_LAST_NOTIFIED_TAG = "last_notified_tag"
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60_000L

    private val executor = Executors.newSingleThreadExecutor()

    fun checkInBackground(
        context: Context,
        force: Boolean = false,
        onResult: (UpdateInfo?, String?) -> Unit
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) {
            return
        }
        executor.execute {
            try {
                val conn = (URL(REPO_LATEST_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "ScreenBridgeAgent")
                }
                val code = conn.responseCode
                if (code != 200) {
                    onResult(null, "Update check returned HTTP $code")
                    return@execute
                }
                val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

                val json = JSONObject(body)
                if (json.optBoolean("draft") || json.optBoolean("prerelease")) {
                    onResult(null, null)
                    return@execute
                }
                val tag = json.optString("tag_name", "").trim()
                if (!isNewer(tag, BuildConfig.VERSION_NAME)) {
                    onResult(null, null)
                    return@execute
                }

                val releaseUrl = json.optString(
                    "html_url",
                    "https://github.com/koushik4475/ScreenBridgeAgent/releases/latest"
                )
                var apkUrl = releaseUrl
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", releaseUrl)
                            break
                        }
                    }
                }
                val info = UpdateInfo(
                    latestTag = tag,
                    apkUrl = apkUrl,
                    releaseUrl = releaseUrl,
                    notes = json.optString("body", "")
                )
                val lastNotified = prefs.getString(KEY_LAST_NOTIFIED_TAG, "")
                if (force || lastNotified != tag) {
                    prefs.edit().putString(KEY_LAST_NOTIFIED_TAG, tag).apply()
                    NotificationHelper.showUpdateNotification(context, info)
                }
                onResult(info, null)
            } catch (e: Exception) {
                onResult(null, e.message ?: "Network error")
            }
        }
    }

    private fun parseVersion(raw: String): List<Int> {
        val clean = raw.trim().removePrefix("v").removePrefix("V").split("+").first()
        return clean.split(".").map { it.toIntOrNull() ?: 0 }
    }

    fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        val r = parseVersion(remoteTag)
        val c = parseVersion(currentVersion)
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }
}
