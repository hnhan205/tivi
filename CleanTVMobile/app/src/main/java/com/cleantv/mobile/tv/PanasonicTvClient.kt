package com.cleantv.mobile.tv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL

data class TvStatus(
    val online: Boolean,
    val transportState: String = "UNKNOWN",
    val volume: Int? = null,
)

class PanasonicTvClient(
    var tvIp: String = "192.168.1.207",
    private val tvPort: Int = 55000,
) {
    companion object {
        private const val NRC_SERVICE = "urn:panasonic-com:service:p00NetworkControl:1"
        private const val AVT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val RC_SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"
    }

    suspend fun discoverTvIp(timeoutMs: Int = 2500): String? = withContext(Dispatchers.IO) {
        val searchMsg = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\n" +
                "ST: urn:panasonic-com:device:p00RemoteController:1\r\n\r\n"
            ).toByteArray()

        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val group = InetAddress.getByName("239.255.255.250")
                socket.send(DatagramPacket(searchMsg, searchMsg.size, group, 1900))
                val buf = ByteArray(2048)
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val response = String(packet.data, 0, packet.length)
                if (response.contains("panasonic", ignoreCase = true) ||
                    response.contains(":55000")
                ) {
                    packet.address.hostAddress
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    suspend fun getStatus(): TvStatus = withContext(Dispatchers.IO) {
        try {
            val stateXml = soapCall(
                "/dmr/control_2",
                AVT_SERVICE,
                "GetTransportInfo",
                "<InstanceID>0</InstanceID>",
                timeoutMs = 2000,
            )
            val state = Regex("<CurrentTransportState>([^<]+)</CurrentTransportState>")
                .find(stateXml)?.groupValues?.getOrNull(1) ?: "UNKNOWN"

            val volXml = soapCall(
                "/dmr/control_0",
                RC_SERVICE,
                "GetVolume",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>",
                timeoutMs = 2000,
            )
            val vol = Regex("<CurrentVolume>([^<]+)</CurrentVolume>")
                .find(volXml)?.groupValues?.getOrNull(1)?.toIntOrNull()

            TvStatus(online = true, transportState = state, volume = vol)
        } catch (_: Exception) {
            TvStatus(online = false)
        }
    }

    suspend fun sendKey(keyEvent: String) = withContext(Dispatchers.IO) {
        soapCall("/nrc/control_0", NRC_SERVICE, "X_SendKey", "<X_KeyEvent>$keyEvent</X_KeyEvent>")
    }

    suspend fun sendString(text: String) = withContext(Dispatchers.IO) {
        soapCall("/nrc/control_0", NRC_SERVICE, "X_SendString", "<X_String>${escapeXml(text)}</X_String>")
    }

    suspend fun launchYouTube() = withContext(Dispatchers.IO) {
        soapCall(
            "/nrc/control_0",
            NRC_SERVICE,
            "X_LaunchApp",
            "<X_AppType>vc_app</X_AppType><X_LaunchKeyword>product_id=0070000200180001</X_LaunchKeyword>",
        )
    }

    suspend fun castStream(
        streamUrl: String,
        mimeType: String = "video/vnd.dlna.mpeg-tts",
        title: String = "CleanTV Live",
    ) = withContext(Dispatchers.IO) {
        runCatching {
            soapCall("/dmr/control_2", AVT_SERVICE, "Stop", "<InstanceID>0</InstanceID>")
        }
        val didl = buildDidl(streamUrl, mimeType, title)
        soapCall(
            "/dmr/control_2",
            AVT_SERVICE,
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID>" +
                "<CurrentURI>${escapeXml(streamUrl)}</CurrentURI>" +
                "<CurrentURIMetaData>${escapeXml(didl)}</CurrentURIMetaData>",
        )
        soapCall("/dmr/control_2", AVT_SERVICE, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
    }

    suspend fun play() = withContext(Dispatchers.IO) {
        soapCall("/dmr/control_2", AVT_SERVICE, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
    }

    suspend fun pause() = withContext(Dispatchers.IO) {
        soapCall("/dmr/control_2", AVT_SERVICE, "Pause", "<InstanceID>0</InstanceID>")
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        soapCall("/dmr/control_2", AVT_SERVICE, "Stop", "<InstanceID>0</InstanceID>")
    }

    suspend fun setVolume(volume: Int) = withContext(Dispatchers.IO) {
        val clamped = volume.coerceIn(0, 100)
        soapCall(
            "/dmr/control_0",
            RC_SERVICE,
            "SetVolume",
            "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$clamped</DesiredVolume>",
        )
    }

    private fun soapCall(
        path: String,
        service: String,
        action: String,
        bodyXml: String,
        timeoutMs: Int = 4000,
    ): String {
        val envelope = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="$service">$bodyXml</u:$action>
  </s:Body>
</s:Envelope>"""
        val conn = (URL("http://$tvIp:$tvPort$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", "\"$service#$action\"")
            setRequestProperty("User-Agent", "CleanTV-Android/1.0 UPnP/1.0")
        }
        conn.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            throw IllegalStateException("TV HTTP $code: $text")
        }
        return text
    }

    private fun buildDidl(mediaUrl: String, mimeType: String, title: String): String {
        val op = if (mimeType == "video/mp4") "01" else "00"
        val flags = "DLNA.ORG_OP=$op;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        return """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${escapeXml(title)}</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo="http-get:*:$mimeType:$flags">${escapeXml(mediaUrl)}</res></item></DIDL-Lite>"""
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}

fun getPhoneWifiIp(): String {
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
    for (intf in interfaces) {
        if (!intf.isUp || intf.isLoopback) continue
        for (addr in intf.inetAddresses) {
            val host = addr.hostAddress ?: continue
            if (!addr.isLoopbackAddress && host.indexOf(':') < 0 && host.startsWith("192.168.")) {
                return host
            }
        }
    }
    return "127.0.0.1"
}
