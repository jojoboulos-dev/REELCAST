package app.reelcast.subs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Keyless OpenSubtitles search, no account needed.
 *
 * First choice: the opensubtitles.org REST search (the one older players use), which also matches by the
 * file's hash. If that fails, the unofficial OpenSubtitles API from
 * github.com/bipuldey19/Opensubtitles-Unofficial-API (hosted demo), which reads opensubtitles.org too.
 */
class OpenSubtitlesOrg {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val restUa = "TemporaryUserAgent"
    private val browserUa = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val mirrorBase = "https://opensubtitles.bymirrorx.eu.org/api"

    suspend fun search(query: String, languages: String, movieHash: String?, sizeBytes: Long): List<SubtitleResult> = withContext(Dispatchers.IO) {
        val langs = languages.split(',').map { toIso639_2(it.trim().lowercase()) }.filter { it.isNotEmpty() }
        val restError: Exception
        try {
            val out = LinkedHashMap<String, SubtitleResult>()
            if (!movieHash.isNullOrBlank() && sizeBytes > 0) restSearch("moviebytesize-$sizeBytes/moviehash-$movieHash", langs).forEach { out.putIfAbsent(it.ref, it) }
            if (query.isNotBlank()) restSearch("query-${seg(query.lowercase().trim())}", langs).forEach { out.putIfAbsent(it.ref, it) }
            return@withContext out.values.toList()
        } catch (e: Exception) {
            restError = e
        }
        try {
            mirrorSearch(query, langs)
        } catch (e: Exception) {
            throw IOException("OpenSubtitles didn't answer (${restError.message ?: "error"}). Try again in a moment.")
        }
    }

    // ---------- opensubtitles.org REST ----------

    private fun restSearch(criteria: String, langs: List<String>): List<SubtitleResult> {
        // Path parts must be in alphabetical order: moviebytesize, moviehash, query, sublanguageid.
        val lang = if (langs.isEmpty()) "" else "/sublanguageid-${langs.joinToString(",")}"
        val url = "https://rest.opensubtitles.org/search/$criteria$lang"
        val text = get(url, restUa, mapOf("X-User-Agent" to restUa))
        val arr = JSONArray(text)
        val out = ArrayList<SubtitleResult>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val link = o.optString("SubDownloadLink").ifBlank { o.optString("ZipDownloadLink") }
            if (link.isBlank()) continue
            out += SubtitleResult(
                fileId = o.optString("IDSubtitleFile").toLongOrNull() ?: i.toLong(),
                fileName = o.optString("SubFileName", "subtitle.srt"),
                language = o.optString("ISO639").ifBlank { o.optString("SubLanguageID") },
                release = o.optString("MovieReleaseName").ifBlank { o.optString("SubFileName") },
                downloads = o.optString("SubDownloadsCnt").toIntOrNull() ?: 0,
                hashMatch = o.optString("MatchedBy") == "moviehash",
                fromTrusted = false,
                source = "OpenSubtitles.org",
                ref = link,
            )
        }
        return out
    }

    // ---------- unofficial API (fallback) ----------

    private fun mirrorSearch(query: String, langs: List<String>): List<SubtitleResult> {
        val out = ArrayList<SubtitleResult>()
        for (lang in langs.ifEmpty { listOf("all") }) {
            val search = JSONObject("{\"r\":" + get("$mirrorBase/$lang/search".toHttpUrl().newBuilder().addQueryParameter("q", query).build().toString(), browserUa) + "}").get("r")
            // Take the first few titles and list their subtitles.
            val titles = objects(search).filter { it.has("id") }.take(3)
            for (t in titles) {
                val id = t.optString("id")
                val view = JSONObject("{\"r\":" + get("$mirrorBase/$lang/view".toHttpUrl().newBuilder().addQueryParameter("id", id).build().toString(), browserUa) + "}").get("r")
                for (s in objects(view)) {
                    val dl = s.optString("download")
                    if (!dl.startsWith("http")) continue
                    out += SubtitleResult(
                        fileId = out.size.toLong(),
                        fileName = s.optString("title", "subtitle"),
                        language = s.optString("language", lang),
                        release = s.optString("title").ifBlank { t.optString("title") },
                        downloads = s.optString("downloads").filter { it.isDigit() }.toIntOrNull() ?: 0,
                        hashMatch = false,
                        fromTrusted = false,
                        source = "OpenSubtitles.org",
                        ref = dl,
                    )
                }
            }
        }
        return out
    }

    /** Every JSON object anywhere inside a response, since the unofficial API nests its lists differently per page. */
    private fun objects(v: Any?): List<JSONObject> = when (v) {
        is JSONObject -> listOf(v) + v.keys().asSequence().flatMap { objects(v.opt(it)) }.toList()
        is JSONArray -> (0 until v.length()).flatMap { objects(v.opt(it)) }
        else -> emptyList()
    }

    // ---------- download ----------

    /** Returns (file name, bytes). The bytes may be gzip or zip; [SubtitleFiles.saveAny] unpacks both. */
    suspend fun download(result: SubtitleResult): Pair<String, ByteArray> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(result.ref)
            .header("User-Agent", if (result.ref.contains("dl.opensubtitles.org")) restUa else browserUa)
            .build()
        val bytes = http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException(if (r.code == 429) "OpenSubtitles download limit reached. Try again later." else "Download failed (${r.code})")
            r.body?.bytes() ?: throw IOException("Empty subtitle file")
        }
        val head = String(bytes, 0, minOf(bytes.size, 600), Charsets.ISO_8859_1)
        if (head.contains("<html", ignoreCase = true) || head.contains("VIP", ignoreCase = false) && bytes.size < 4000) {
            throw IOException("OpenSubtitles sent a web page instead of the subtitle (its free download limit). Try another result or later.")
        }
        result.fileName to bytes
    }

    private fun get(url: String, ua: String, extra: Map<String, String> = emptyMap()): String {
        val rb = Request.Builder().url(url).header("User-Agent", ua).header("Accept", "application/json")
        extra.forEach { (k, v) -> rb.header(k, v) }
        http.newCall(rb.build()).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return t
        }
    }

    private fun seg(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        /** Two-letter codes from Settings to the three-letter ones opensubtitles.org uses. */
        fun toIso639_2(code: String): String = when (code) {
            "en" -> "eng"; "ar" -> "ara"; "fr" -> "fre"; "es" -> "spa"; "de" -> "ger"; "it" -> "ita"
            "pt" -> "por"; "tr" -> "tur"; "ru" -> "rus"; "fa" -> "per"; "ur" -> "urd"; "hi" -> "hin"
            "nl" -> "dut"; "el" -> "ell"; "he" -> "heb"; "zh" -> "chi"; "ja" -> "jpn"; "ko" -> "kor"
            else -> code
        }
    }
}
