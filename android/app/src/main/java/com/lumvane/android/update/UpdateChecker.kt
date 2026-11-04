package com.lumvane.android.update

import com.lumvane.android.sub.SubscriptionClient
import com.lumvane.android.sub.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream

data class AvailableRelease(val version: String, val pageUrl: String)

object UpdateChecker {
    private const val apiUrl = "https://api.github.com/repos/0fells/Lumvane/releases/latest"
    const val releaseUrl = "https://github.com/0fells/Lumvane/releases/latest"
    private const val maxResponseBytes = 1024L * 1024L

    internal fun isNewerVersion(candidate: String, current: String): Boolean {
        val candidateParts = versionParts(candidate) ?: return false
        val currentParts = versionParts(current) ?: return false
        val count = maxOf(candidateParts.size, currentParts.size)
        for (index in 0 until count) {
            val left = candidateParts.getOrElse(index) { 0 }
            val right = currentParts.getOrElse(index) { 0 }
            if (left != right) return left > right
        }
        return false
    }

    internal fun parseLatestVersion(json: String): String? = runCatching {
        Json.parseToJsonElement(json).jsonObject["tag_name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    suspend fun check(currentVersion: String, client: OkHttpClient = SubscriptionClient.defaultClient()): AvailableRelease? {
        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Lumvane/$currentVersion")
            .build()
        return runCatching {
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                val length = body.contentLength()
                if (length > maxResponseBytes) return@use null
                val text = readLimited(body.byteStream()) ?: return@use null
                val version = parseLatestVersion(text) ?: return@use null
                if (isNewerVersion(version, currentVersion)) AvailableRelease(version, releaseUrl) else null
            }
        }.getOrNull()
    }

    private fun versionParts(value: String): List<Int>? {
        val normalized = value.trim().removePrefix("v").removePrefix("V").substringBefore('-')
        if (normalized.isEmpty()) return null
        return normalized.split('.').map { it.toIntOrNull()?.takeIf { part -> part >= 0 } ?: return null }
    }

    private fun readLimited(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxResponseBytes) return null
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }
}
