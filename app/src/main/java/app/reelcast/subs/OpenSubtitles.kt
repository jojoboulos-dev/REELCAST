package app.reelcast.subs

import app.reelcast.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SubtitleResult(
    val fileId: Long,
    val fileName: String,
    val language: String,
    val release: String,
    val downloads: Int,
    val hashMatch: Boolean,
    val fromTrusted: Boolean,
    /** Which service it came from, shown in the list. */
    val source: String = "OpenSubtitles",
    /** Service-specific download reference (SubDL: the file path). */
    val ref: String = "",
)

/**
 * Client for the official OpenSubtitles REST API (https://opensubtitles.stoplight.io).
 * Needs an API key from opensubtitles.com; a username and password raise the daily download limit.
 */
class OpenSubtitles(
    private val apiKey: String,
    private val username: String,
    private val password: String,
    private val tokenStore: () -> String,
    private val saveToken: (String) -> Unit,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val base = "https://api.opensubtitles.com/api/v1"
    private val userAgent = "Reelcast v${BuildConfig.VERSION_NAME}"
    private val json = "application/json".toMediaType()

    suspend fun search(query: String, languages: String, movieHash: String?): List<SubtitleResult> = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Add your OpenSubtitles API key in Settings first." }
        // The API wants parameters in alphabetical order and lower case.
        val params = sortedMapOf<String, String>()
        if (languages.isNotBlank()) params["languages"] = languages.lowercase().split(',').map { it.trim() }.filter { it.isNotEmpty() }.sorted().joinToString(",")
        if (!movieHash.isNullOrBlank()) params["moviehash"] = movieHash
        if (query.isNotBlank()) params["query"] = query.lowercase().trim()
        val url = "$base/subtitles".toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val body = execute(Request.Builder().url(url).headers()).let { JSONObject(it) }
        val data = body.optJSONArray("data") ?: return@withContext emptyList()
        val out = ArrayList<SubtitleResult>()
        for (i in 0 until data.length()) {
            val attrs = data.getJSONObject(i).optJSONObject("attributes") ?: continue
            val files = attrs.optJSONArray("files") ?: continue
            if (files.length() == 0) continue
            val file = files.getJSONObject(0)
            out += SubtitleResult(
                fileId = file.optLong("file_id"),
                fileName = file.optString("file_name", attrs.optString("release", "subtitle")),
                language = attrs.optString("language", ""),
                release = attrs.optString("release", ""),
                downloads = attrs.optInt("download_count", 0),
                hashMatch = attrs.optBoolean("moviehash_match", false),
                fromTrusted = attrs.optBoolean("from_trusted", false),
            )
        }
        out.sortedWith(compareByDescending<SubtitleResult> { it.hashMatch }.thenByDescending { it.downloads })
    }

    /** Returns (file name, bytes). */
    suspend fun download(fileId: Long): Pair<String, ByteArray> = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Add your OpenSubtitles API key in Settings first." }
        val token = ensureToken()
        val reqBody = JSONObject().put("file_id", fileId).put("sub_format", "srt").toString().toRequestBody(json)
        val rb = Request.Builder().url("$base/download").headers().post(reqBody)
        if (token.isNotEmpty()) rb.header("Authorization", "Bearer $token")
        val res = JSONObject(execute(rb))
        val link = res.optString("link").ifBlank { throw IOException(res.optString("message", "No download link")) }
        val name = res.optString("file_name", "subtitle.srt")
        val bytes = http.newCall(Request.Builder().url(link).header("User-Agent", userAgent).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Download failed (${r.code})")
            r.body?.bytes() ?: throw IOException("Empty subtitle file")
        }
        name to bytes
    }

    private fun ensureToken(): String {
        val existing = tokenStore()
        if (existing.isNotEmpty() || username.isBlank() || password.isBlank()) return existing
        val body = JSONObject().put("username", username).put("password", password).toString().toRequestBody(json)
        return try {
            val res = JSONObject(execute(Request.Builder().url("$base/login").headers().post(body)))
            res.optString("token").also { if (it.isNotEmpty()) saveToken(it) }
        } catch (e: Exception) {
            "" // Fall back to anonymous downloads.
        }
    }

    private fun Request.Builder.headers(): Request.Builder = this
        .header("Api-Key", apiKey)
        .header("User-Agent", userAgent)
        .header("Accept", "application/json")

    private fun execute(rb: Request.Builder): String {
        http.newCall(rb.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull().orEmpty()
                when (r.code) {
                    401, 403 -> throw IOException(msg.ifBlank { "OpenSubtitles refused the API key or login." })
                    406 -> throw IOException(msg.ifBlank { "Daily download limit reached." })
                    429 -> throw IOException("Too many requests. Wait a moment and try again.")
                    else -> throw IOException(msg.ifBlank { "OpenSubtitles error ${r.code}" })
                }
            }
            return text
        }
    }
}
