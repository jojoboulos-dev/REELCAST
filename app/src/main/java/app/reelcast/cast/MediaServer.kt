package app.reelcast.cast

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A small HTTP server that hands the video (with byte-range support) and its subtitles to the TV.
 * Samsung TVs ask for subtitles with the "getcaptionInfo.sec" header and expect "CaptionInfo.sec" back.
 */
class MediaServer(private val context: Context) {

    class Entry(
        val uri: Uri,
        val mime: String,
        val size: Long,
        val subtitle: File?,
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    val port: Int get() = server?.localPort ?: 0

    @Synchronized
    fun start() {
        if (server?.isClosed == false) return
        val s = ServerSocket(0)
        server = s
        Thread({
            while (!s.isClosed) {
                val client = try { s.accept() } catch (e: Exception) { break }
                pool.execute { handle(client) }
            }
        }, "reelcast-http").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        entries.clear()
    }

    /** Registers a file and returns its token. Old entries are dropped so only the current video is served. */
    fun publish(entry: Entry): String {
        entries.clear()
        val token = UUID.randomUUID().toString().replace("-", "").take(16)
        entries[token] = entry
        return token
    }

    fun videoUrl(host: String, token: String, ext: String) = "http://$host:$port/v/$token/video.$ext"
    fun subtitleUrl(host: String, token: String) = "http://$host:$port/s/$token/subtitle.srt"

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val requestLine = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val i = line.indexOf(':')
                    if (i > 0) headers[line.substring(0, i).trim().lowercase(Locale.US)] = line.substring(i + 1).trim()
                }
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val path = parts[1].substringBefore('?')
                val seg = path.trim('/').split('/')
                if (seg.size < 2) return notFound(out)
                val entry = entries[seg[1]] ?: return notFound(out)
                when (seg[0]) {
                    "v" -> serveVideo(entry, method, headers, out, s.inetAddress.hostAddress ?: "")
                    "s" -> serveSubtitle(entry, method, out)
                    else -> notFound(out)
                }
            } catch (e: SocketException) {
                // TV closed the connection (normal when it seeks).
            } catch (e: Exception) {
                Log.w("Reelcast", "HTTP error", e)
            }
        }
    }

    private fun serveVideo(e: Entry, method: String, headers: Map<String, String>, out: OutputStream, peer: String) {
        val size = e.size
        var start = 0L
        var end = size - 1
        var partial = false
        headers["range"]?.let { r ->
            val m = Regex("bytes=(\\d*)-(\\d*)").find(r)
            if (m != null) {
                val a = m.groupValues[1]
                val b = m.groupValues[2]
                if (a.isEmpty() && b.isNotEmpty()) {
                    start = (size - b.toLong()).coerceAtLeast(0)
                } else {
                    start = a.toLongOrNull() ?: 0
                    if (b.isNotEmpty()) end = minOf(b.toLong(), size - 1)
                }
                partial = true
            }
        }
        if (start >= size && size > 0) {
            writeHead(out, "416 Range Not Satisfiable", listOf("Content-Range" to "bytes */$size", "Content-Length" to "0"))
            return
        }
        val length = end - start + 1
        val h = ArrayList<Pair<String, String>>()
        h += "Content-Type" to e.mime
        h += "Content-Length" to length.toString()
        h += "Accept-Ranges" to "bytes"
        h += "transferMode.dlna.org" to "Streaming"
        h += "contentFeatures.dlna.org" to DLNA_FEATURES
        h += "realTimeInfo.dlna.org" to "DLNA.ORG_TLAG=*"
        h += "Connection" to "close"
        if (partial) h += "Content-Range" to "bytes $start-$end/$size"
        if (e.subtitle != null) {
            val host = Discovery.localAddressFor(peer) ?: ""
            val token = entries.entries.firstOrNull { it.value === e }?.key
            if (token != null && host.isNotEmpty()) h += "CaptionInfo.sec" to subtitleUrl(host, token)
        }
        writeHead(out, if (partial) "206 Partial Content" else "200 OK", h)
        if (method == "HEAD") return

        val pfd = context.contentResolver.openFileDescriptor(e.uri, "r") ?: return
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { fis ->
            fis.channel.position(start)
            copy(fis, out, length)
        }
    }

    private fun serveSubtitle(e: Entry, method: String, out: OutputStream) {
        val f = e.subtitle ?: return notFound(out)
        // UTF-8 with a byte order mark; Samsung TVs show Arabic and accented text correctly this way.
        val body = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + f.readBytes()
        writeHead(out, "200 OK", listOf(
            "Content-Type" to "text/srt; charset=utf-8",
            "Content-Length" to body.size.toString(),
            "transferMode.dlna.org" to "Interactive",
            "contentFeatures.dlna.org" to "DLNA.ORG_OP=01;DLNA.ORG_CI=0",
            "Connection" to "close",
        ))
        if (method != "HEAD") out.write(body)
        out.flush()
    }

    private fun notFound(out: OutputStream) {
        writeHead(out, "404 Not Found", listOf("Content-Length" to "0", "Connection" to "close"))
    }

    private fun writeHead(out: OutputStream, status: String, headers: List<Pair<String, String>>) {
        val sb = StringBuilder("HTTP/1.1 ").append(status).append("\r\n")
        sb.append("Server: Android UPnP/1.1 Reelcast/0.1\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun copy(input: InputStream, out: OutputStream, length: Long) {
        val buf = ByteArray(256 * 1024)
        var remaining = length
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) return sb.toString()
        }
    }

    companion object {
        const val DLNA_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

        fun mimeFor(name: String, fromResolver: String?): String {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            return when (ext) {
                "mkv" -> "video/x-matroska"
                "mp4", "m4v" -> "video/mp4"
                "avi" -> "video/x-msvideo"
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "ts", "m2ts", "mts" -> "video/mp2t"
                "wmv" -> "video/x-ms-wmv"
                "flv" -> "video/x-flv"
                "3gp" -> "video/3gpp"
                "mpg", "mpeg" -> "video/mpeg"
                else -> fromResolver ?: "video/mp4"
            }
        }
    }
}
