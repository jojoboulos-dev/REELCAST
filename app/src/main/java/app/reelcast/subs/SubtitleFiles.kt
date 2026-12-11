package app.reelcast.subs

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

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
        text = text.replace("\r\n", "\n").replace('\r', '\n')
        val base = name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "subtitle" }
        val f = File(dir(context), "${keyFor(videoUri)}_$base.srt")
        f.writeText(text, Charsets.UTF_8)
        return f
    }

    fun importFromUri(context: Context, videoUri: String, source: Uri, fallbackCharset: String): File? {
        val name = source.lastPathSegment?.substringAfterLast('/') ?: "subtitle.srt"
        val bytes = context.contentResolver.openInputStream(source)?.use { it.readBytes() } ?: return null
        return save(context, videoUri, name, bytes, fallbackCharset)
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
