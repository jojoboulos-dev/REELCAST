package app.reelcast.cast

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class UpnpException(message: String, val errorCode: Int? = null) : IOException(message)

/** Minimal SOAP client for the AVTransport and RenderingControl services. */
class UpnpControl(private val renderer: Renderer) {

    private val avt = "urn:schemas-upnp-org:service:AVTransport:1"
    private val rcs = "urn:schemas-upnp-org:service:RenderingControl:1"

    fun setUri(url: String, metadata: String, readTimeoutMs: Int = 45_000) {
        call(renderer.avTransportControl, avt, "SetAVTransportURI",
            listOf("InstanceID" to "0", "CurrentURI" to url, "CurrentURIMetaData" to metadata), readTimeoutMs)
    }

    fun play() = call(renderer.avTransportControl, avt, "Play", listOf("InstanceID" to "0", "Speed" to "1"))
    fun pause() = call(renderer.avTransportControl, avt, "Pause", listOf("InstanceID" to "0"))
    fun stop() = call(renderer.avTransportControl, avt, "Stop", listOf("InstanceID" to "0"))

    fun seek(positionMs: Long) = call(renderer.avTransportControl, avt, "Seek",
        listOf("InstanceID" to "0", "Unit" to "REL_TIME", "Target" to hms(positionMs)))

    /** Returns PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING, NO_MEDIA_PRESENT, ... */
    fun transportState(): String {
        val r = call(renderer.avTransportControl, avt, "GetTransportInfo", listOf("InstanceID" to "0"), 4000)
        return tag(r, "CurrentTransportState") ?: "UNKNOWN"
    }

    /** Position and duration in milliseconds. */
    fun position(): Pair<Long, Long> {
        val r = call(renderer.avTransportControl, avt, "GetPositionInfo", listOf("InstanceID" to "0"), 4000)
        return parseHms(tag(r, "RelTime")) to parseHms(tag(r, "TrackDuration"))
    }

    fun volume(): Int? {
        val ctl = renderer.renderingControl ?: return null
        val r = call(ctl, rcs, "GetVolume", listOf("InstanceID" to "0", "Channel" to "Master"), 4000)
        return tag(r, "CurrentVolume")?.toIntOrNull()
    }

    fun setVolume(v: Int) {
        val ctl = renderer.renderingControl ?: return
        call(ctl, rcs, "SetVolume", listOf("InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to v.coerceIn(0, 100).toString()))
    }

    fun setMute(mute: Boolean) {
        val ctl = renderer.renderingControl ?: return
        call(ctl, rcs, "SetMute", listOf("InstanceID" to "0", "Channel" to "Master", "DesiredMute" to if (mute) "1" else "0"))
    }

    private fun call(controlUrl: String, service: String, action: String, args: List<Pair<String, String>>, readTimeoutMs: Int = 8000): String {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
            append("<s:Body><u:").append(action).append(" xmlns:u=\"").append(service).append("\">")
            for ((k, v) in args) append('<').append(k).append('>').append(xmlEscape(v)).append("</").append(k).append('>')
            append("</u:").append(action).append("></s:Body></s:Envelope>")
        }.toByteArray(Charsets.UTF_8)

        val c = URL(controlUrl).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 5000
            c.readTimeout = readTimeoutMs
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            c.setRequestProperty("SOAPACTION", "\"$service#$action\"")
            c.setRequestProperty("User-Agent", "Android UPnP/1.1 Reelcast/0.1")
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val upnpCode = tag(text, "errorCode")?.toIntOrNull()
                val desc = tag(text, "errorDescription") ?: "HTTP $code"
                throw UpnpException("$action failed: $desc", upnpCode)
            }
            return text
        } finally {
            c.disconnect()
        }
    }

    companion object {
        fun tag(xml: String, name: String): String? {
            val m = Regex("<(?:[A-Za-z0-9_]+:)?$name(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[A-Za-z0-9_]+:)?$name>").find(xml) ?: return null
            return xmlUnescape(m.groupValues[1].trim())
        }

        fun xmlEscape(s: String): String = buildString(s.length + 16) {
            for (ch in s) when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }

        fun xmlUnescape(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

        fun hms(ms: Long): String {
            val t = (ms.coerceAtLeast(0)) / 1000
            return "%d:%02d:%02d".format(t / 3600, (t % 3600) / 60, t % 60)
        }

        fun parseHms(s: String?): Long {
            if (s.isNullOrBlank() || s == "NOT_IMPLEMENTED") return 0
            val parts = s.split(':')
            if (parts.size != 3) return 0
            val h = parts[0].toLongOrNull() ?: 0
            val m = parts[1].toLongOrNull() ?: 0
            val sec = parts[2].toDoubleOrNull() ?: 0.0
            return ((h * 3600 + m * 60) * 1000 + (sec * 1000).toLong())
        }
    }
}
