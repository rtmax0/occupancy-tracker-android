package cn.vvip.occupancytracker.camera.rtsp

import cn.vvip.occupancytracker.diagnostics.quietly
import cn.vvip.occupancytracker.camera.CameraError
import cn.vvip.occupancytracker.camera.CameraException
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** RTSP 响应。头名称统一为小写。 */
class RtspResponse(val statusCode: Int, val headers: Map<String, List<String>>, val body: String) {
    fun header(name: String): String? = headers[name.lowercase()]?.firstOrNull()
}

/** DESCRIBE 的结果。 */
class RtspDescription(val track: VideoTrack, val trackUrl: String, val aggregateUrl: String)

/**
 * 最小化的 RTSP 客户端：仅支持 RTP over TCP（interleaved）与单路视频轨道。
 * 所有方法都是阻塞调用，由摄像头采集线程独占使用；[close] 可从其他线程调用以中断阻塞。
 * 网络与协议错误统一转换为带分类的 [CameraException]。
 */
class RtspClient(
    private val target: RtspTarget,
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 10_000,
) : Closeable {
    private var socket: Socket? = null
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream
    private var cseq = 0
    private var session: String? = null
    private var authenticator: RtspAuthenticator? = null
    private var supportsGetParameter = false
    private var playing = false

    /** 服务器声明的会话超时（秒）。 */
    var sessionTimeoutSeconds: Int = 60
        private set

    fun connect() {
        val s = Socket()
        socket = s
        try {
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(target.host, target.port), connectTimeoutMs)
            s.soTimeout = readTimeoutMs
            input = DataInputStream(BufferedInputStream(s.getInputStream(), 64 * 1024))
            output = s.getOutputStream()
        } catch (e: UnknownHostException) {
            throw CameraException(CameraError.INVALID_ADDRESS, "无法解析主机名", e)
        } catch (e: IllegalArgumentException) {
            throw CameraException(CameraError.INVALID_ADDRESS, null, e)
        } catch (e: SocketTimeoutException) {
            throw CameraException(CameraError.UNREACHABLE, "连接摄像头超时，请检查 IP 地址与网络", e)
        } catch (e: ConnectException) {
            throw CameraException(CameraError.UNREACHABLE, "摄像头拒绝连接，请检查 RTSP 端口", e)
        } catch (e: NoRouteToHostException) {
            throw CameraException(CameraError.UNREACHABLE, null, e)
        } catch (e: IOException) {
            throw CameraException(CameraError.UNREACHABLE, null, e)
        }
    }

    /** OPTIONS + DESCRIBE：完成认证并返回视频轨道信息。 */
    fun describe(): RtspDescription {
        val options = request("OPTIONS", target.requestUrl)
        if (options.statusCode == 200) {
            supportsGetParameter = options.header("public")?.contains("GET_PARAMETER", ignoreCase = true) == true
        }
        val response = request("DESCRIBE", target.requestUrl, listOf("Accept: application/sdp"))
        when (response.statusCode) {
            200 -> Unit
            400, 404, 406, 410, 451, 454 -> throw CameraException(CameraError.STREAM_NOT_FOUND, "视频流地址错误（RTSP ${response.statusCode}）")
            else -> throw unexpected(response)
        }
        val sdp = SdpParser.parse(response.body)
        val track = sdp.videoTrack ?: throw CameraException(
            CameraError.UNSUPPORTED_CODEC,
            sdp.unsupportedVideoCodec?.let { "视频编码 $it 不支持，请在摄像头中改为 H.264 或 H.265" } ?: "视频流中没有可用的视频轨道",
        )
        val base = response.header("content-base") ?: response.header("content-location") ?: target.requestUrl
        val aggregate = sdp.sessionControl?.takeIf { it.startsWith("rtsp://", ignoreCase = true) } ?: base
        return RtspDescription(track, SdpParser.resolveControl(base, track.control), aggregate)
    }

    fun setup(description: RtspDescription) {
        val response = request("SETUP", description.trackUrl, listOf("Transport: RTP/AVP/TCP;unicast;interleaved=0-1"))
        when (response.statusCode) {
            200 -> Unit
            461 -> throw CameraException(CameraError.PROTOCOL, "摄像头不支持 RTSP over TCP 取流")
            404, 454 -> throw CameraException(CameraError.STREAM_NOT_FOUND, "视频流地址错误（RTSP ${response.statusCode}）")
            else -> throw unexpected(response)
        }
        val sessionHeader = response.header("session") ?: throw CameraException(CameraError.PROTOCOL, "摄像头未返回会话标识")
        session = sessionHeader.substringBefore(';').trim()
        Regex("timeout=(\\d+)").find(sessionHeader)?.let { sessionTimeoutSeconds = it.groupValues[1].toInt().coerceIn(10, 600) }
    }

    fun play(description: RtspDescription) {
        val response = request("PLAY", description.aggregateUrl, listOf("Range: npt=0.000-"))
        if (response.statusCode != 200) throw unexpected(response)
        playing = true
    }

    /**
     * 读取下一个视频 RTP 包（interleaved 通道 0）。其间收到的 RTCP 包与 RTSP 响应会被跳过。
     * 超过读超时没有任何数据时抛出 TIMEOUT；连接被关闭时抛出 STREAM_LOST。
     */
    fun readVideoPacket(): ByteArray {
        try {
            while (true) {
                val first = input.readUnsignedByte()
                if (first == '$'.code) {
                    val channel = input.readUnsignedByte()
                    val length = input.readUnsignedShort()
                    val data = ByteArray(length)
                    input.readFully(data)
                    if (channel == 0) return data
                } else {
                    skipInlineResponse(first)
                }
            }
        } catch (e: SocketTimeoutException) {
            throw CameraException(CameraError.TIMEOUT, "超过 ${readTimeoutMs / 1000} 秒未收到视频数据", e)
        } catch (e: IOException) {
            throw CameraException(CameraError.STREAM_LOST, null, e)
        }
    }

    /** 发送保活请求；响应在 [readVideoPacket] 中被跳过。 */
    fun sendKeepAlive() {
        try {
            send(if (supportsGetParameter) "GET_PARAMETER" else "OPTIONS", target.requestUrl, emptyList())
        } catch (e: IOException) {
            throw CameraException(CameraError.STREAM_LOST, null, e)
        }
    }

    override fun close() {
        val s = socket ?: return
        socket = null
        if (playing && session != null) {
            quietly {
                s.soTimeout = 500
                send("TEARDOWN", target.requestUrl, emptyList())
            }
        }
        quietly { s.close() }
    }

    private fun request(method: String, url: String, extraHeaders: List<String> = emptyList()): RtspResponse {
        try {
            send(method, url, extraHeaders)
            var response = readResponse()
            if (response.statusCode == 401) {
                val challenge = AuthChallenge.choose(response.headers["www-authenticate"].orEmpty())
                if (target.username.isEmpty()) throw CameraException(CameraError.AUTH_FAILED, "摄像头要求认证，请填写用户名和密码")
                if (challenge == null) throw CameraException(CameraError.PROTOCOL, "摄像头使用了不支持的认证方式")
                authenticator = RtspAuthenticator(target.username, target.password, challenge)
                send(method, url, extraHeaders)
                response = readResponse()
                if (response.statusCode == 401) throw CameraException(CameraError.AUTH_FAILED)
            }
            if (response.statusCode == 403) throw CameraException(CameraError.AUTH_FAILED, "摄像头拒绝访问（RTSP 403），请检查账号权限或是否被锁定")
            return response
        } catch (e: SocketTimeoutException) {
            throw CameraException(CameraError.TIMEOUT, null, e)
        } catch (e: IOException) {
            throw CameraException(CameraError.STREAM_LOST, "连接被摄像头关闭", e)
        }
    }

    private fun send(method: String, url: String, extraHeaders: List<String>) {
        val sb = StringBuilder()
        sb.append(method).append(' ').append(url).append(" RTSP/1.0\r\n")
        sb.append("CSeq: ").append(++cseq).append("\r\n")
        sb.append("User-Agent: OccupancyTracker\r\n")
        authenticator?.let { sb.append("Authorization: ").append(it.authorization(method, url)).append("\r\n") }
        session?.let { sb.append("Session: ").append(it).append("\r\n") }
        extraHeaders.forEach { sb.append(it).append("\r\n") }
        sb.append("\r\n")
        synchronized(output) {
            output.write(sb.toString().toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }

    private fun readResponse(): RtspResponse {
        val statusLine = readLine()
        return readResponseAfterStatus(statusLine)
    }

    private fun readResponseAfterStatus(statusLine: String): RtspResponse {
        val parts = statusLine.split(' ', limit = 3)
        if (parts.size < 2 || !parts[0].startsWith("RTSP/")) {
            throw CameraException(CameraError.PROTOCOL, "该地址不是 RTSP 服务，请检查端口")
        }
        val status = parts[1].toIntOrNull() ?: throw CameraException(CameraError.PROTOCOL)
        val headers = HashMap<String, MutableList<String>>()
        while (true) {
            val line = readLine()
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers.getOrPut(line.substring(0, idx).trim().lowercase()) { ArrayList(1) }.add(line.substring(idx + 1).trim())
        }
        val length = headers["content-length"]?.firstOrNull()?.toIntOrNull() ?: 0
        if (length < 0 || length > MAX_BODY_BYTES) throw CameraException(CameraError.PROTOCOL)
        val body = ByteArray(length)
        input.readFully(body)
        return RtspResponse(status, headers, String(body, Charsets.UTF_8))
    }

    /** 播放过程中出现的 RTSP 响应（保活应答等）：读完并丢弃。 */
    private fun skipInlineResponse(firstByte: Int) {
        val rest = readLine()
        val line = firstByte.toChar() + rest
        if (line.startsWith("RTSP/")) {
            readResponseAfterStatus(line)
        } else if (line.isNotBlank()) {
            // 服务器主动发来的请求（如 ANNOUNCE）：读掉头部即可
            while (readLine().isNotEmpty()) { /* 跳过 */ }
        }
    }

    private fun readLine(): String {
        val buffer = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) throw EOFException()
            if (b == '\n'.code) break
            if (b != '\r'.code) buffer.write(b)
            if (buffer.size() > MAX_LINE_BYTES) throw CameraException(CameraError.PROTOCOL, "该地址不是 RTSP 服务，请检查端口")
        }
        return buffer.toString("UTF-8")
    }

    private fun unexpected(response: RtspResponse) =
        CameraException(CameraError.PROTOCOL, "摄像头返回 RTSP 状态码 ${response.statusCode}")

    private companion object {
        const val MAX_LINE_BYTES = 8 * 1024
        const val MAX_BODY_BYTES = 256 * 1024
    }
}
