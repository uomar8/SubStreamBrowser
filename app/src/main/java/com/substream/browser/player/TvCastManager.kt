package com.substream.browser.player

import android.content.Context
import android.net.wifi.WifiManager
import com.substream.browser.model.VideoStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import kotlin.concurrent.thread

data class TvCastDevice(
    val id: String,
    val name: String,
    val controlUrl: String,
    val host: String,
)

/**
 * Zero-dependency DLNA / UPnP TV Caster + Local HTTP Header-Relay Proxy.
 *
 * - Discovers Samsung, LG, Sony, Android TV, Kodi, and DLNA renderers on local Wi-Fi via SSDP.
 * - Starts an optional local HTTP proxy on the phone's Wi-Fi IP so streams requiring custom
 *   Referer/Origin/Cookie headers or local downloaded files cast cleanly to any TV.
 */
class TvCastManager(
    private val context: Context,
    private val httpClient: OkHttpClient,
) {
    private var proxyServer: ServerSocket? = null
    @Volatile private var proxyRunning = false
    @Volatile private var activeCastDevice: TvCastDevice? = null

    suspend fun discoverDevices(timeoutMs: Int = 2500): List<TvCastDevice> = withContext(Dispatchers.IO) {
        val locations = LinkedHashSet<String>()
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wm?.createMulticastLock("SubStream:DlnaScan")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        try {
            val mSearch = (
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n"
                ).toByteArray(Charsets.UTF_8)

            DatagramSocket().use { socket ->
                socket.soTimeout = 600
                val group = InetAddress.getByName("239.255.255.250")
                socket.send(DatagramPacket(mSearch, mSearch.size, group, 1900))
                val endAt = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < endAt) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val resp = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val locLine = resp.lines().firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
                        val loc = locLine?.substringAfter(':')?.trim()
                        if (!loc.isNullOrBlank()) locations.add(loc)
                    } catch (_: SocketTimeoutException) {
                        // continue until timeoutMs
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // ignore discovery errors
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
        }

        locations.mapNotNull { loc ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            parseDeviceDescription(loc)
        }.distinctBy { it.controlUrl }
    }

    private val castGen = com.substream.browser.model.SessionGeneration()
    private val proxyGen = com.substream.browser.model.SessionGeneration()

    suspend fun castVideo(device: TvCastDevice, video: VideoStream): Result<String> = withContext(Dispatchers.IO) {
        val myGen = castGen.next()
        fun fence() { if (!castGen.isCurrent(myGen)) throw kotlinx.coroutines.CancellationException("cast superseded") }
        try {
            fence()
            val mediaUrl = if (video.headers.isNotEmpty() || video.url.startsWith("file://") || video.url.startsWith("content://")) {
                startLocalProxy(video)
            } else {
                stopLocalProxy()
                video.url
            }
            fence()
            sendSoap(
                controlUrl = device.controlUrl,
                action = "SetAVTransportURI",
                bodyXml = """
                    <u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                      <InstanceID>0</InstanceID>
                      <CurrentURI>${xmlEscape(mediaUrl)}</CurrentURI>
                      <CurrentURIMetaData></CurrentURIMetaData>
                    </u:SetAVTransportURI>
                """.trimIndent(),
            )
            fence()
            sendSoap(
                controlUrl = device.controlUrl,
                action = "Play",
                bodyXml = """
                    <u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                      <InstanceID>0</InstanceID>
                      <Speed>1</Speed>
                    </u:Play>
                """.trimIndent(),
            )
            if (castGen.isCurrent(myGen)) activeCastDevice = device
            Result.success("Casting to ${device.name}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (castGen.isCurrent(myGen)) stopLocalProxy()
            throw e
        } catch (e: Exception) {
            if (castGen.isCurrent(myGen)) stopLocalProxy()
            Result.failure(e)
        }
    }

    suspend fun stopCast() = withContext(Dispatchers.IO) {
        castGen.next()
        val dev = activeCastDevice
        activeCastDevice = null
        stopLocalProxy()
        if (dev != null) {
            runCatching {
                sendSoap(
                    controlUrl = dev.controlUrl,
                    action = "Stop",
                    bodyXml = """
                        <u:Stop xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                          <InstanceID>0</InstanceID>
                        </u:Stop>
                    """.trimIndent(),
                )
            }
        }
    }

    fun release() {
        castGen.next()
        stopLocalProxy()
    }

    @Synchronized
    private fun startLocalProxy(video: VideoStream): String {
        stopLocalProxy()
        val myProxyGen = proxyGen.next()
        val ip = getLocalWifiIpv4() ?: error("Connect to Wi-Fi to cast")
        val server = ServerSocket(0)
        proxyServer = server
        proxyRunning = true
        val port = server.localPort
        val proxyBase = "http://$ip:$port"

        thread(name = "SubStreamCastProxy", isDaemon = true) {
            while (proxyRunning && proxyGen.isCurrent(myProxyGen) && !server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use { sock ->
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                            val reqLine = reader.readLine() ?: return@runCatching
                            val reqTarget = reqLine.split(' ').getOrNull(1) ?: "/"
                            var rangeHeader: String? = null
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Range:", ignoreCase = true)) {
                                    rangeHeader = line.substringAfter(':').trim()
                                }
                            }
                            val out = sock.getOutputStream()
                            val isHead = reqLine.startsWith("HEAD", ignoreCase = true)
                            if (video.url.startsWith("file://")) {
                                val file = File(URI(video.url))
                                val total = file.length()
                                val ct = guessMimeType(file.name)
                                serveLocalRange(out, total, ct, rangeHeader, isHead) { start, len ->
                                    java.io.RandomAccessFile(file, "r").use { raf ->
                                        raf.seek(start)
                                        copyExact(raf, out, len)
                                    }
                                }
                            } else if (video.url.startsWith("content://")) {
                                val uri = android.net.Uri.parse(video.url)
                                val ct = context.contentResolver.getType(uri) ?: "video/mp4"
                                val total = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                                if (total > 0L) {
                                    serveLocalRange(out, total, ct, rangeHeader, isHead) { start, len ->
                                        context.contentResolver.openInputStream(uri)?.use { ins ->
                                            var skipped = 0L
                                            while (skipped < start) {
                                                val s = ins.skip(start - skipped)
                                                if (s <= 0) { if (ins.read() == -1) break else skipped++ } else skipped += s
                                            }
                                            copyStreamExact(ins, out, len)
                                        }
                                    }
                                } else {
                                    val header = "HTTP/1.1 200 OK\r\nContent-Type: $ct\r\nConnection: close\r\n\r\n"
                                    out.write(header.toByteArray())
                                    if (!isHead) context.contentResolver.openInputStream(uri)?.use { it.copyTo(out, 65536) }
                                    out.flush()
                                }
                            } else {
                                val targetUrl = if (reqTarget.startsWith("/seg?u=")) {
                                    java.net.URLDecoder.decode(reqTarget.removePrefix("/seg?u="), "UTF-8")
                                } else {
                                    video.url
                                }
                                val reqB = Request.Builder().url(targetUrl)
                                video.headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqB.header(k, v) }
                                if (!rangeHeader.isNullOrBlank()) reqB.header("Range", rangeHeader)
                                httpClient.newCall(reqB.build()).execute().use { resp ->
                                    val ct = resp.header("Content-Type") ?: "video/mp4"
                                    val isM3u8 = targetUrl.contains(".m3u8", true) || ct.contains("mpegurl", true)
                                    if (isM3u8 && resp.isSuccessful) {
                                        val rawBody = resp.body?.string().orEmpty()
                                        val rewritten = rewriteHlsPlaylist(rawBody, targetUrl, proxyBase)
                                        val bytes = rewritten.toByteArray(Charsets.UTF_8)
                                        val hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                        out.write(hdr.toByteArray())
                                        if (!isHead) out.write(bytes)
                                        out.flush()
                                    } else {
                                        val cl = resp.header("Content-Length")
                                        val cr = resp.header("Content-Range")
                                        val status = if (resp.code == 206) "206 Partial Content" else "200 OK"
                                        val sb = StringBuilder("HTTP/1.1 $status\r\nContent-Type: $ct\r\nAccept-Ranges: bytes\r\n")
                                        if (cl != null) sb.append("Content-Length: $cl\r\n")
                                        if (cr != null) sb.append("Content-Range: $cr\r\n")
                                        sb.append("Connection: close\r\n\r\n")
                                        out.write(sb.toString().toByteArray())
                                        if (!isHead) resp.body?.byteStream()?.use { it.copyTo(out, 65536) }
                                        out.flush()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        val ext = if (video.streamType == "hls") "m3u8" else "mp4"
        return "$proxyBase/stream.$ext"
    }

    private fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "ts" -> "video/mp2t"
        "m3u8" -> "application/vnd.apple.mpegurl"
        else -> "video/mp4"
    }

    private fun serveLocalRange(
        out: java.io.OutputStream,
        total: Long,
        contentType: String,
        rangeHeader: String?,
        isHead: Boolean,
        writer: (start: Long, len: Long) -> Unit,
    ) {
        var start = 0L
        var end = (total - 1L).coerceAtLeast(0L)
        var isRange = false
        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
            isRange = true
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val sStr = spec.substringBefore('-')
            val eStr = spec.substringAfter('-', "")
            start = sStr.toLongOrNull() ?: 0L
            end = eStr.toLongOrNull()?.coerceAtMost(total - 1L) ?: (total - 1L)
        }
        val len = (end - start + 1L).coerceAtLeast(0L)
        val status = if (isRange) "206 Partial Content" else "200 OK"
        val sb = StringBuilder("HTTP/1.1 $status\r\nContent-Type: $contentType\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
        if (isRange) sb.append("Content-Range: bytes $start-$end/$total\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray())
        if (!isHead && len > 0L) writer(start, len)
        out.flush()
    }

    private fun copyExact(raf: java.io.RandomAccessFile, out: java.io.OutputStream, len: Long) {
        val buf = ByteArray(65536)
        var rem = len
        while (rem > 0L) {
            val n = raf.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            rem -= n
        }
    }

    private fun copyStreamExact(ins: java.io.InputStream, out: java.io.OutputStream, len: Long) {
        val buf = ByteArray(65536)
        var rem = len
        while (rem > 0L) {
            val n = ins.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            rem -= n
        }
    }

    private fun rewriteHlsPlaylist(body: String, baseUrl: String, proxyBase: String): String =
        runCatching {
            CastHlsRewriter.rewriteHlsPlaylist(body, baseUrl) { resolved ->
                "$proxyBase/seg?u=${java.net.URLEncoder.encode(resolved, "UTF-8")}"
            }
        }.getOrDefault(body)

    @Synchronized
    private fun stopLocalProxy() {
        proxyRunning = false
        runCatching { proxyServer?.close() }
        proxyServer = null
    }

    private fun parseDeviceDescription(locationUrl: String): TvCastDevice? = runCatching {
        val req = Request.Builder().url(locationUrl).build()
        val xml = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        val friendlyName = Regex("<friendlyName>(.*?)</friendlyName>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            .ifBlank { URI(locationUrl).host ?: "Smart TV" }

        val serviceBlock = Regex(
            "<service>.*?AVTransport:1.*?</service>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(xml)?.value ?: return null

        val controlPath = Regex("<controlURL>(.*?)</controlURL>", RegexOption.DOT_MATCHES_ALL)
            .find(serviceBlock)?.groupValues?.getOrNull(1)?.trim() ?: return null

        val absControl = URI(locationUrl).resolve(controlPath).toString()
        TvCastDevice(
            id = absControl,
            name = friendlyName,
            controlUrl = absControl,
            host = URI(locationUrl).host.orEmpty(),
        )
    }.getOrNull()

    private fun sendSoap(controlUrl: String, action: String, bodyXml: String) {
        val envelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>$bodyXml</s:Body>
            </s:Envelope>
        """.trimIndent()
        val req = Request.Builder()
            .url(controlUrl)
            .header("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#$action\"")
            .post(envelope.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("TV returned HTTP ${resp.code}")
        }
    }

    private fun getLocalWifiIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
