package app.reelcast.cast

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URL

/** A DLNA/UPnP media renderer, for example a Samsung TV. */
data class Renderer(
    val udn: String,
    val friendlyName: String,
    val manufacturer: String,
    val modelName: String,
    val location: String,
    val avTransportControl: String,
    val renderingControl: String?,
    val connectionManagerControl: String?,
) {
    val host: String get() = runCatching { URL(location).host }.getOrDefault("")
}

object DescriptionParser {
    /** Parses a UPnP device description. Returns null when the device has no AVTransport service. */
    fun parse(xml: String, location: String): Renderer? {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))

        var urlBase: String? = null
        var friendlyName: String? = null
        var manufacturer = ""
        var modelName = ""
        var udn: String? = null
        var deviceType = ""
        var bestDeviceIsRenderer = false

        var serviceType: String? = null
        var controlUrl: String? = null
        var avt: String? = null
        var rc: String? = null
        var cm: String? = null

        val path = ArrayList<String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':')
                    path.add(name)
                    if (name == "service") { serviceType = null; controlUrl = null }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty() && path.isNotEmpty()) {
                        val tag = path.last()
                        val parent = path.getOrNull(path.size - 2)
                        when {
                            tag == "URLBase" -> urlBase = text
                            tag == "serviceType" -> serviceType = text
                            tag == "controlURL" -> controlUrl = text
                            parent == "device" -> {
                                // Prefer the device that is itself a MediaRenderer; otherwise the root device.
                                when (tag) {
                                    "deviceType" -> {
                                        deviceType = text
                                        if (text.contains("MediaRenderer")) bestDeviceIsRenderer = true
                                    }
                                    "friendlyName" -> if (friendlyName == null || deviceType.contains("MediaRenderer")) friendlyName = text
                                    "manufacturer" -> if (manufacturer.isEmpty()) manufacturer = text
                                    "modelName" -> if (modelName.isEmpty() || deviceType.contains("MediaRenderer")) modelName = text
                                    "UDN" -> if (udn == null || (deviceType.contains("MediaRenderer") && bestDeviceIsRenderer)) udn = text
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.substringAfter(':')
                    if (name == "service") {
                        val st = serviceType.orEmpty()
                        val cu = controlUrl
                        if (cu != null) {
                            when {
                                st.contains(":AVTransport:") && avt == null -> avt = cu
                                st.contains(":RenderingControl:") && rc == null -> rc = cu
                                st.contains(":ConnectionManager:") && cm == null -> cm = cu
                            }
                        }
                    }
                    if (path.isNotEmpty()) path.removeAt(path.size - 1)
                }
            }
            event = parser.next()
        }
        if (avt == null || udn == null) return null
        val base = urlBase?.takeIf { it.startsWith("http") } ?: location
        fun abs(u: String?): String? = u?.let { runCatching { URL(URL(base), it).toString() }.getOrNull() }
        return Renderer(
            udn = udn!!,
            friendlyName = friendlyName ?: "TV",
            manufacturer = manufacturer,
            modelName = modelName,
            location = location,
            avTransportControl = abs(avt)!!,
            renderingControl = abs(rc),
            connectionManagerControl = abs(cm),
        )
    }
}
