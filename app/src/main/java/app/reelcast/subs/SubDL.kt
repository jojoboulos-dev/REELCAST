package app.reelcast.subs

import app.reelcast.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Client for the SubDL API (https://subdl.com/api-doc). Strong on Arabic subtitles.
 * Search needs a free API key from a SubDL account; downloads need no key (they come as zip files).
 */
class SubDL(private val apiKey: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val userAgent = "Reelcast v${BuildConfig.VERSION_NAME}"

    suspend fun search(query: String, languages: String): List<SubtitleResult> = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Add your SubDL key in Settings first." }
        val langs = languages.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.joinToString(",")
        val url = "https://api.subdl.com/api/v1/subtitles".toHttpUrl().newBuilder()
            .addQueryParameter("api_key", apiKey)
            .addQueryParameter("film_name", query.trim())
            .addQueryParameter("subs_per_page", "30")
            .apply { if (langs.isNotEmpty()) addQueryParameter("languages", langs) }
            .build()
        val text = http.newCall(Request.Builder().url(url).header("User-Agent", userAgent).build()).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(t).optString("error") }.getOrNull().orEmpty()
                when (r.code) {
                    401, 403 -> throw IOException(msg.ifBlank { "SubDL refused the key. Check it in Settings." })
                    429 -> throw IOException("Too many searches. Wait a moment and try again.")
                    else -> throw IOException(msg.ifBlank { "SubDL error ${r.code}" })
                }
            }
            t
        }
        val body = JSONObject(text)
        if (!body.optBoolean("status", false)) {
            val err = body.optString("error")
            // "not found" style answers are just an empty result.
            if (err.contains("found", ignoreCase = true) || err.isBlank()) return@withContext emptyList()
            throw IOException(err)
        }
        val subs = body.optJSONArray("subtitles") ?: return@withContext emptyList()
        val out = ArrayList<SubtitleResult>()
        for (i in 0 until subs.length()) {
            val s = subs.getJSONObject(i)
            val path = s.optString("url")
            if (path.isBlank()) continue
            val release = s.optString("release_name").ifBlank { s.optString("name") }
            out += SubtitleResult(
                fileId = i.toLong(),
                fileName = s.optString("name", "subtitle.zip"),
                language = s.optString("language").ifBlank { s.optString("lang") },
                release = release,
                downloads = 0,
                hashMatch = false,
                fromTrusted = false,
                source = "SubDL",
                ref = path,
            )
        }
        out
    }

    /** Returns (file name, bytes). The bytes are usually a zip holding the subtitle. */
    suspend fun download(result: SubtitleResult): Pair<String, ByteArray> = withContext(Dispatchers.IO) {
        val path = if (result.ref.startsWith("/")) result.ref else "/${result.ref}"
        val req = Request.Builder().url("https://dl.subdl.com$path").header("User-Agent", userAgent).build()
        val bytes = http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException(if (r.code == 429) "Daily download limit reached." else "Download failed (${r.code})")
            r.body?.bytes() ?: throw IOException("Empty subtitle file")
        }
        result.fileName.ifBlank { "subtitle.zip" } to bytes
    }
}
