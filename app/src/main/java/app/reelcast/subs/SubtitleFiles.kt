package app.reelcast.subs

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Keeps every subtitle as a clean UTF-8 .srt file inside the app, so the phone player and the TV get the same text.
 */
object SubtitleFiles {

    fun dir(context: Context): File = File(context.filesDir, "subtitles").apply { mkdirs() }

    private fun keyFor(videoUri: String): String {
        val md = MessageDigest.getInstance("SHA-1").digest(videoUri.toByteArray())
        return md.take(8).joinToString("") { "%02x".format(it) }
    }

    /** Saves raw subtitle bytes for a video. Converts the text to UTF-8 and WebVTT to SRT. */
    fun save(context: Context, videoUri: String, name: String, raw: ByteArray, fallbackCharset: String): File {
        var text = decode(raw, fallbackCharset)
        if (name.endsWith(".vtt", ignoreCase = true) || text.trimStart().startsWith("WEBVTT")) text = vttToSrt(text)
        else if (name.endsWith(".ass", true) || name.endsWith(".ssa", true) || text.contains("[Events]")) text = assToSrt(text)
        text = text.replace("\r\n", "\n").replace('\r', '\n')
        val base = name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "subtitle" }
        val f = File(dir(context), "${keyFor(videoUri)}_$base.srt")
        f.writeText(text, Charsets.UTF_8)
        return f
    }

    private val SUB_EXT = setOf("srt", "vtt", "ass", "ssa")

    /**
     * Imports a subtitle the user picked, such as one downloaded from a website. Takes .srt, .vtt, .ass and .ssa,
     * and .zip files holding any of them (sites like SubDL hand out zips). In a zip, picks the file whose
     * name is closest to the video's.
     */
    fun importFromUri(context: Context, videoUri: String, videoName: String, source: Uri, fallbackCharset: String): File? {
        val name = displayName(context, source) ?: source.lastPathSegment?.substringAfterLast('/') ?: "subtitle.srt"
        val bytes = context.contentResolver.openInputStream(source)?.use { it.readBytes() } ?: return null
        return saveAny(context, videoUri, videoName, name, bytes, fallbackCharset)
    }

    /** Saves a subtitle file, or the best-matching subtitle inside a zip. Returns null if a zip holds none. */
    fun saveAny(context: Context, videoUri: String, videoName: String, name: String, raw: ByteArray, fallbackCharset: String): File? {
        // opensubtitles.org hands out gzip files: unpack those first.
        val isGzip = raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()
        val bytes = if (isGzip) java.util.zip.GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() } else raw
        val cleanName = if (isGzip) name.removeSuffix(".gz") else name
        val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            bytes[2] == 3.toByte() && bytes[3] == 4.toByte()
        if (!isZip) return save(context, videoUri, cleanName, bytes, fallbackCharset)
        val entries = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val entryName = e.name.substringAfterLast('/')
                if (!e.isDirectory && entryName.substringAfterLast('.', "").lowercase() in SUB_EXT) {
                    entries += entryName to zip.readBytes().also { require(it.size < 8_000_000) }
                }
            }
        }
        val best = entries.maxByOrNull { (n, _) -> closeness(n, videoName) * 10 + if (n.endsWith(".srt", true)) 1 else 0 } ?: return null
        return save(context, videoUri, best.first, best.second, fallbackCharset)
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** How many words two file names share, ignoring dots, case and the extension. */
    fun closeness(a: String, b: String): Int {
        fun words(s: String) = s.substringBeforeLast('.').lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.toSet()
        return (words(a) intersect words(b)).size
    }

    /** Looks for a subtitle next to the video file (works where the system still allows file paths). */
    fun findSidecar(context: Context, videoUri: String, videoPath: String?, fallbackCharset: String): File? {
        if (videoPath == null) return null
        val video = File(videoPath)
        val stem = video.nameWithoutExtension
        val parent = video.parentFile ?: return null
        val candidates = runCatching { parent.listFiles() }.getOrNull() ?: return null
        val match = candidates.firstOrNull {
            it.isFile && it.name.startsWith(stem, ignoreCase = true) &&
                (it.extension.equals("srt", true) || it.extension.equals("vtt", true))
        } ?: return null
        val bytes = runCatching { match.readBytes() }.getOrNull() ?: return null
        return save(context, videoUri, match.name, bytes, fallbackCharset)
    }

    private fun decode(raw: ByteArray, fallback: String): String {
        // Byte order marks first.
        if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte())
            return String(raw, 3, raw.size - 3, Charsets.UTF_8)
        if (raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte()) return String(raw, 2, raw.size - 2, Charsets.UTF_16LE)
        if (raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()) return String(raw, 2, raw.size - 2, Charsets.UTF_16BE)
        // Strict UTF-8; if that fails, use the chosen fallback (Windows-1256 by default, for Arabic).
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString()
        } catch (e: Exception) {
            val cs = runCatching { Charset.forName(fallback) }.getOrDefault(Charset.forName("windows-1252"))
            String(raw, cs)
        }
    }

    private fun vttToSrt(vtt: String): String {
        val lines = vtt.replace("\r\n", "\n").split('\n')
        val out = StringBuilder()
        var n = 1
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.contains("-->")) {
                val times = line.split("-->").map { fixTime(it.trim().substringBefore(' ')) }
                out.append(n++).append('\n').append(times[0]).append(" --> ").append(times.getOrElse(1) { times[0] }).append('\n')
                i++
                while (i < lines.size && lines[i].isNotBlank()) { out.append(lines[i]).append('\n'); i++ }
                out.append('\n')
            }
            i++
        }
        return out.toString()
    }

    /** Turns Advanced SubStation (.ass/.ssa) dialogue into SRT; styling tags are dropped. */
    private fun assToSrt(ass: String): String {
        val lines = ass.replace("\r\n", "\n").split('\n')
        var fields = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        var inEvents = false
        val cues = mutableListOf<Triple<Long, Long, String>>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("[")) { inEvents = line.equals("[Events]", true); continue }
            if (!inEvents) continue
            if (line.startsWith("Format:", true)) {
                fields = line.substringAfter(':').split(',').map { it.trim().lowercase() }
            } else if (line.startsWith("Dialogue:", true)) {
                val parts = line.substringAfter(':').split(',', limit = fields.size).map { it.trim() }
                if (parts.size < fields.size) continue
                val start = assTime(parts[fields.indexOf("start")]) ?: continue
                val end = assTime(parts[fields.indexOf("end")]) ?: continue
                val text = parts[fields.indexOf("text").takeIf { it >= 0 } ?: (fields.size - 1)]
                    .replace(Regex("\\{[^}]*\\}"), "")
                    .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
                    .trim()
                if (text.isNotEmpty()) cues += Triple(start, end, text)
            }
        }
        val out = StringBuilder()
        cues.sortedBy { it.first }.forEachIndexed { i, (s, e, t) ->
            out.append(i + 1).append('\n').append(srtTime(s)).append(" --> ").append(srtTime(e)).append('\n').append(t).append("\n\n")
        }
        return out.toString()
    }

    private fun assTime(t: String): Long? {
        val m = Regex("(\\d+):(\\d{1,2}):(\\d{1,2})[.,](\\d{1,3})").find(t) ?: return null
        val (h, mi, se, frac) = m.destructured
        val ms = when (frac.length) { 1 -> frac.toLong() * 100; 2 -> frac.toLong() * 10; else -> frac.toLong() }
        return ((h.toLong() * 60 + mi.toLong()) * 60 + se.toLong()) * 1000 + ms
    }

    private fun srtTime(ms: Long): String =
        "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

    private fun fixTime(t: String): String {
        val withHours = if (t.count { it == ':' } == 1) "00:$t" else t
        return withHours.replace('.', ',')
    }
}

/** The OpenSubtitles file hash: size + 64-bit sums of the first and last 64 KB. */
object MovieHash {
    private const val CHUNK = 64 * 1024

    fun compute(context: Context, uri: Uri): String? = try {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        val size = pfd.statSize
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream ->
            if (size < CHUNK * 2) return null
            stream.channel.let { ch ->
                var hash = size
                val buf = ByteBuffer.allocate(CHUNK).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (offset in listOf(0L, size - CHUNK)) {
                    buf.clear()
                    ch.position(offset)
                    while (buf.hasRemaining()) if (ch.read(buf) < 0) break
                    buf.flip()
                    val longs = buf.asLongBuffer()
                    while (longs.hasRemaining()) hash += longs.get()
                }
                "%016x".format(hash)
            }
        }
    } catch (e: Exception) {
        null
    }
}
