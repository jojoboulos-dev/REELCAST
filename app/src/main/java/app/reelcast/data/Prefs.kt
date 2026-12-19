package app.reelcast.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A TV (or other DLNA renderer) the app has found before. Kept so it can be reached without multicast. */
data class SavedRenderer(val udn: String, val name: String, val location: String)

/** Small wrapper over SharedPreferences. Everything stays on the phone. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("reelcast", Context.MODE_PRIVATE)
    private val resume = context.getSharedPreferences("reelcast_resume", Context.MODE_PRIVATE)
    private val subs = context.getSharedPreferences("reelcast_subs", Context.MODE_PRIVATE)

    // ---- settings ----
    var subdlApiKey: String
        get() = sp.getString("subdl_api_key", "") ?: ""
        set(v) = sp.edit().putString("subdl_api_key", v.trim()).apply()
    var openSubtitlesApiKey: String
        get() = sp.getString("os_api_key", "") ?: ""
        set(v) = sp.edit().putString("os_api_key", v.trim()).apply()
    var openSubtitlesUser: String
        get() = sp.getString("os_user", "") ?: ""
        set(v) = sp.edit().putString("os_user", v.trim()).apply()
    var openSubtitlesPassword: String
        get() = sp.getString("os_pass", "") ?: ""
        set(v) = sp.edit().putString("os_pass", v).apply()
    var openSubtitlesToken: String
        get() = sp.getString("os_token", "") ?: ""
        set(v) = sp.edit().putString("os_token", v).apply()
    var subtitleLanguages: String
        get() = sp.getString("sub_langs", "en,ar") ?: "en,ar"
        set(v) = sp.edit().putString("sub_langs", v.replace(" ", "").lowercase()).apply()
    /** Used when a subtitle file is not valid UTF-8. Windows-1256 suits Arabic subtitles. */
    var subtitleFallbackCharset: String
        get() = sp.getString("sub_charset", "windows-1256") ?: "windows-1256"
        set(v) = sp.edit().putString("sub_charset", v.trim()).apply()
    var subtitleTextScale: Float
        get() = sp.getFloat("sub_scale", 1.0f)
        set(v) = sp.edit().putFloat("sub_scale", v).apply()
    var seekStepSeconds: Int
        get() = sp.getInt("seek_step", 10)
        set(v) = sp.edit().putInt("seek_step", v.coerceIn(5, 60)).apply()
    var resumePlayback: Boolean
        get() = sp.getBoolean("resume", true)
        set(v) = sp.edit().putBoolean("resume", v).apply()

    // ---- hidden folders (folder id -> name, so Settings can list them) ----
    private val _hiddenFolders = MutableStateFlow(readHiddenFolders())
    val hiddenFolders: StateFlow<Map<String, String>> = _hiddenFolders.asStateFlow()

    fun hideFolder(id: String, name: String) = writeHiddenFolders(_hiddenFolders.value + (id to name))
    fun unhideFolder(id: String) = writeHiddenFolders(_hiddenFolders.value - id)

    private fun readHiddenFolders(): Map<String, String> = try {
        val o = JSONObject(sp.getString("hidden_folders", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    } catch (e: Exception) {
        emptyMap()
    }

    private fun writeHiddenFolders(map: Map<String, String>) {
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v) }
        sp.edit().putString("hidden_folders", o.toString()).apply()
        _hiddenFolders.value = map
    }

    // ---- last played ----
    var lastPlayedUri: String?
        get() = sp.getString("last_uri", null)
        set(v) = sp.edit().putString("last_uri", v).apply()
    var lastPlayedTitle: String?
        get() = sp.getString("last_title", null)
        set(v) = sp.edit().putString("last_title", v).apply()

    // ---- resume positions ----
    fun resumePosition(uri: String): Long = resume.getLong(uri, 0L)
    fun saveResumePosition(uri: String, posMs: Long, durationMs: Long) {
        val e = resume.edit()
        // Forget the position when the video is (nearly) finished or barely started.
        if (posMs < 5_000 || (durationMs > 0 && posMs > durationMs - 10_000)) e.remove(uri) else e.putLong(uri, posMs)
        e.apply()
    }

    // ---- external subtitle per video ----
    fun subtitleFor(uri: String): String? = subs.getString(uri, null)
    fun setSubtitleFor(uri: String, path: String?) {
        if (path == null) subs.edit().remove(uri).apply() else subs.edit().putString(uri, path).apply()
    }

    // ---- remembered renderers ----
    fun savedRenderers(): List<SavedRenderer> {
        val raw = sp.getString("renderers", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                SavedRenderer(o.getString("udn"), o.getString("name"), o.getString("location"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun rememberRenderer(r: SavedRenderer) {
        val list = savedRenderers().filterNot { it.udn == r.udn }.toMutableList()
        list.add(0, r)
        writeRenderers(list.take(10))
    }

    fun forgetRenderer(udn: String) = writeRenderers(savedRenderers().filterNot { it.udn == udn })

    private fun writeRenderers(list: List<SavedRenderer>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("udn", it.udn).put("name", it.name).put("location", it.location)) }
        sp.edit().putString("renderers", arr.toString()).apply()
    }

    var lastRendererUdn: String?
        get() = sp.getString("last_renderer", null)
        set(v) = sp.edit().putString("last_renderer", v).apply()
}
