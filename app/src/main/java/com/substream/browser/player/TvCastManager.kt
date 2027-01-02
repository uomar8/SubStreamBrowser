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
    val manufacturer: String = "",
    val modelName: String = "",
    val udn: String = "",
)

data class DlnaPlaybackStatus(
    val transportState: String,
    val relTimeMs: Long,
    val durationMs: Long,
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
    @Volatile var activeSubtitleSrtUrl: String? = null

    suspend fun discoverDevices(timeoutMs: Int = 4000): List<TvCastDevice> = withContext(Dispatchers.IO) {
        val locations = LinkedHashSet<String>()
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wm?.createMulticastLock("SubStream:DlnaScan")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        val lanIp = LanSubtitleServer.findLanIpv4()
        val targets = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "upnp:rootdevice",
        )

        try {
            val socket = if (lanIp != null) {
                runCatching { DatagramSocket(java.net.InetSocketAddress(lanIp, 0)) }.getOrElse { DatagramSocket() }
            } else {
                DatagramSocket()
            }
            socket.use { sock ->
                sock.reuseAddress = true
                sock.soTimeout = 700
                val group = InetAddress.getByName("239.255.255.250")
                targets.forEach { st ->
                    val probe = (
                        "M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: 239.255.255.250:1900\r\n" +
                            "MAN: \"ssdp:discover\"\r\n" +
                            "MX: 2\r\n" +
                            "ST: $st\r\n\r\n"
                        ).toByteArray(Charsets.UTF_8)
                    runCatching { sock.send(DatagramPacket(probe, probe.size, group, 1900)) }
                }
                val endAt = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < endAt) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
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
        } catch (e: Exception) {
            com.substream.browser.model.AiTrace.log("CAST_ERR", "ssdp ${e.javaClass.simpleName}: ${e.message?.take(80)}")
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
        }

        val devices = locations.mapNotNull { loc ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            parseDeviceDescription(loc)
        }.distinctBy { it.controlUrl }
        com.substream.browser.model.AiTrace.log("CAST_SCAN", "iface=${lanIp ?: "any"} locations=${locations.size} devices=${devices.size}")
        devices
    }

    private val castGen = com.substream.browser.model.SessionGeneration()
    private val proxyGen = com.substream.browser.model.SessionGeneration()
    private val subtitleServer = LanSubtitleServer()

    suspend fun castVideo(
        device: TvCastDevice,
        video: VideoStream,
        subtitleCues: List<com.substream.browser.model.SubtitleCue> = emptyList(),
        subtitleDisplayMode: com.substream.browser.model.SubtitleDisplayMode = com.substream.browser.model.SubtitleDisplayMode.TRANSLATED_ONLY,
    ): Result<String> = withContext(Dispatchers.IO) {
        val myGen = castGen.next()
        fun fence() { if (!castGen.isCurrent(myGen)) throw kotlinx.coroutines.CancellationException("cast superseded") }
        try {
            fence()
            val useProxy = video.headers.isNotEmpty() || video.url.startsWith("file://") || video.url.startsWith("content://")
            val mediaUrl = if (useProxy) {
                startLocalProxy(video)
            } else {
                stopLocalProxy()
                video.url
            }
            val srtUrl = if (subtitleCues.isNotEmpty() && subtitleDisplayMode != com.substream.browser.model.SubtitleDisplayMode.OFF) {
                subtitleServer.publishBoth(subtitleCues, subtitleDisplayMode)?.srtUrl
            } else {
                null
            }
            activeSubtitleSrtUrl = srtUrl
            com.substream.browser.model.AiTrace.log("CAST_START", "type=${video.streamType} proxy=$useProxy srt=${srtUrl != null}")
            if (srtUrl != null) {
                com.substream.browser.model.AiTrace.log("CAST_SUB", "dlna srt cues=${subtitleCues.size} mode=${subtitleDisplayMode.name}")
            }
            val mime = when (video.streamType.lowercase()) {
                "hls" -> "application/vnd.apple.mpegurl"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                else -> "video/mp4"
            }
            val subXml = if (srtUrl != null) {
                val esc = xmlEscape(srtUrl)
                """<res protocolInfo="http-get:*:text/srt:*">$esc</res><sec:CaptionInfoEx sec:type="srt">$esc</sec:CaptionInfoEx>"""
            } else {
                ""
            }
            val didl = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:sec="http://www.sec.co.kr/"><item id="0" parentID="-1" restricted="1"><dc:title>${xmlEscape(video.label.ifBlank { "SubStream Video" })}</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo="http-get:*:$mime:*">${xmlEscape(mediaUrl)}</res>$subXml</item></DIDL-Lite>"""
            fence()
            sendSoap(
                controlUrl = device.controlUrl,
                action = "SetAVTransportURI",
                bodyXml = """
                    <u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                      <InstanceID>0</InstanceID>
                      <CurrentURI>${xmlEscape(mediaUrl)}</CurrentURI>
                      <CurrentURIMetaData>${xmlEscape(didl)}</CurrentURIMetaData>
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
            if (castGen.isCurrent(myGen)) { activeSubtitleSrtUrl = null; subtitleServer.close(); stopLocalProxy() }
            throw e
        } catch (e: Exception) {
            com.substream.browser.model.AiTrace.log("CAST_ERR", "${e.javaClass.simpleName}: ${e.message?.take(80)}")
            if (castGen.isCurrent(myGen)) { activeSubtitleSrtUrl = null; subtitleServer.close(); stopLocalProxy() }
            Result.failure(e)
        }
    }

    suspend fun stopCast() = withContext(Dispatchers.IO) {
        castGen.next()
        val dev = activeCastDevice
        activeCastDevice = null
        activeSubtitleSrtUrl = null
        subtitleServer.close()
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
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    fun release() {
        castGen.next()
        activeSubtitleSrtUrl = null
        subtitleServer.close()
        stopLocalProxy()
    }

    private var proxyPool: java.util.concurrent.ThreadPoolExecutor? = null

    @Synchronized
    private fun startLocalProxy(video: VideoStream): String {
        stopLocalProxy()
        val myProxyGen = proxyGen.next()
        val ip = getLocalWifiIpv4() ?: error("Connect to Wi-Fi to cast")
        val server = ServerSocket(0)
        proxyServer = server
        proxyRunning = true
        val pool = java.util.concurrent.ThreadPoolExecutor(
            1, 8, 30L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
        )
        proxyPool = pool
        val port = server.localPort
        val proxyBase = "http://$ip:$port"
        val videoHost = runCatching { URI(video.url).host }.getOrNull()
        val headMime = when (video.streamType.lowercase()) {
            "hls" -> "application/vnd.apple.mpegurl"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            else -> guessMimeType(video.url)
        }

        thread(name = "SubStreamCastProxy", isDaemon = true) {
            while (proxyRunning && proxyGen.isCurrent(myProxyGen) && !server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                try {
                    pool.execute {
                        client.use { sock ->
                            runCatching {
                                sock.soTimeout = 10_000
                                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                                val reqLine = reader.readLine() ?: return@runCatching
                                val reqTarget = reqLine.split(' ').getOrNull(1) ?: "/"
                                var rangeHeader: String? = null
                                var wantsCaptionInfo = false
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.startsWith("Range:", ignoreCase = true)) {
                                        rangeHeader = line.substringAfter(':').trim()
                                    } else if (line.startsWith("getCaptionInfo.sec:", ignoreCase = true)) {
                                        wantsCaptionInfo = true
                                    }
                                }
                                val out = sock.getOutputStream()
                                val isHead = reqLine.startsWith("HEAD", ignoreCase = true)
                                if (reqLine.startsWith("OPTIONS", ignoreCase = true)) {
                                    out.write("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Allow-Headers: Content-Type, Accept-Encoding, Range\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.flush()
                                    return@runCatching
                                }
                                if (isHead && wantsCaptionInfo && !activeSubtitleSrtUrl.isNullOrBlank()) {
                                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: $headMime\r\nAccept-Ranges: bytes\r\n" +
                                        "Access-Control-Allow-Origin: *\r\nCaptionInfo.sec: $activeSubtitleSrtUrl\r\nConnection: close\r\n\r\n"
                                    out.write(hdr.toByteArray())
                                    out.flush()
                                    return@runCatching
                                }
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
                                    val isSegProxy = reqTarget.startsWith("/seg?u=")
                                    val targetUrl = if (isSegProxy) {
                                        java.net.URLDecoder.decode(reqTarget.removePrefix("/seg?u="), "UTF-8")
                                    } else {
                                        video.url
                                    }
                                    if (isSegProxy && !com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl(targetUrl, allowBlob = false)) {
                                        out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                        out.flush()
                                        return@runCatching
                                    }
                                    val targetHost = runCatching { URI(targetUrl).host }.getOrNull()
                                    val sameOrigin = videoHost != null && targetHost != null && videoHost.equals(targetHost, ignoreCase = true)
                                    val reqB = Request.Builder().url(targetUrl)
                                    video.headers.forEach { (k, v) ->
                                        val sensitive = k.equals("Cookie", true) || k.equals("Authorization", true)
                                        if (k.isNotBlank() && v.isNotBlank() && (!sensitive || sameOrigin)) reqB.header(k, v)
                                    }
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
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    runCatching { client.close() }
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
        runCatching { proxyPool?.shutdownNow() }
        proxyPool = null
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

        val manufacturer = Regex("<manufacturer>(.*?)</manufacturer>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val modelName = Regex("<modelName>(.*?)</modelName>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val udn = Regex("<UDN>(.*?)</UDN>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        val absControl = URI(locationUrl).resolve(controlPath).toString()
        TvCastDevice(
            id = absControl,
            name = friendlyName,
            controlUrl = absControl,
            host = URI(locationUrl).host.orEmpty(),
            manufacturer = manufacturer,
            modelName = modelName,
            udn = udn,
        )
    }.getOrNull()

    /** Polls UPnP GetPositionInfo + GetTransportInfo to detect TV-remote Pause/Seek/Forward changes. */
    suspend fun pollPlaybackStatus(device: TvCastDevice): DlnaPlaybackStatus? = withContext(Dispatchers.IO) {
        runCatching {
            val posXml = sendSoapResponse(
                device.controlUrl,
                "GetPositionInfo",
                """<u:GetPositionInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:GetPositionInfo>""",
            )
            val trXml = sendSoapResponse(
                device.controlUrl,
                "GetTransportInfo",
                """<u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:GetTransportInfo>""",
            )
            val rel = Regex("<RelTime>(.*?)</RelTime>").find(posXml)?.groupValues?.getOrNull(1).orEmpty()
            val dur = Regex("<TrackDuration>(.*?)</TrackDuration>").find(posXml)?.groupValues?.getOrNull(1).orEmpty()
            val state = Regex("<CurrentTransportState>(.*?)</CurrentTransportState>").find(trXml)?.groupValues?.getOrNull(1).orEmpty()
            DlnaPlaybackStatus(state, parseHmsMs(rel), parseHmsMs(dur))
        }.getOrNull()
    }

    private fun parseHmsMs(hms: String): Long {
        val parts = hms.trim().split(':')
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val s = parts[2].substringBefore('.').toLongOrNull() ?: return 0L
        return (h * 3600L + m * 60L + s) * 1000L
    }

    private fun sendSoapResponse(controlUrl: String, action: String, bodyXml: String): String {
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
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("TV returned HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }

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
