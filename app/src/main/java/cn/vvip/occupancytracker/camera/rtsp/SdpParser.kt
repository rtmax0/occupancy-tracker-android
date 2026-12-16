package cn.vvip.occupancytracker.camera.rtsp

import java.util.Base64

enum class VideoCodec(val label: String, val mimeType: String) {
    H264("H.264", "video/avc"),
    H265("H.265", "video/hevc"),
}

/** SDP 中的视频轨道描述。[parameterSets] 为不带起始码的 VPS/SPS/PPS NAL 单元。 */
class VideoTrack(
    val codec: VideoCodec,
    val payloadType: Int,
    val control: String,
    val parameterSets: List<ByteArray>,
)

class SdpInfo(
    val videoTrack: VideoTrack?,
    /** 存在视频轨道但编码不受支持时的编码名称，用于错误提示。 */
    val unsupportedVideoCodec: String?,
    val sessionControl: String?,
)

object SdpParser {
    fun parse(sdp: String): SdpInfo {
        var sessionControl: String? = null
        var inMedia = false
        var isVideo = false
        var payloadTypes: List<Int> = emptyList()
        var control = ""
        val rtpmap = HashMap<Int, String>()
        val fmtp = HashMap<Int, String>()
        var track: VideoTrack? = null
        var unsupported: String? = null

        fun finishMedia() {
            if (!inMedia || !isVideo || track != null) return
            for (pt in payloadTypes) {
                val encoding = rtpmap[pt]?.substringBefore('/')?.uppercase() ?: continue
                val codec = when (encoding) {
                    "H264" -> VideoCodec.H264
                    "H265", "HEVC" -> VideoCodec.H265
                    else -> null
                }
                if (codec == null) {
                    unsupported = unsupported ?: encoding
                    continue
                }
                track = VideoTrack(codec, pt, control, parseParameterSets(codec, fmtp[pt].orEmpty()))
                return
            }
        }

        for (rawLine in sdp.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("m=") -> {
                    finishMedia()
                    inMedia = true
                    val parts = line.substring(2).split(' ')
                    isVideo = parts.firstOrNull() == "video"
                    payloadTypes = parts.drop(3).mapNotNull { it.toIntOrNull() }
                    control = ""
                    rtpmap.clear()
                    fmtp.clear()
                }
                line.startsWith("a=control:") -> {
                    val value = line.substringAfter("a=control:").trim()
                    if (inMedia) control = value else sessionControl = value
                }
                inMedia && line.startsWith("a=rtpmap:") -> {
                    val body = line.substringAfter("a=rtpmap:")
                    body.substringBefore(' ').toIntOrNull()?.let { rtpmap[it] = body.substringAfter(' ', "").trim() }
                }
                inMedia && line.startsWith("a=fmtp:") -> {
                    val body = line.substringAfter("a=fmtp:")
                    body.substringBefore(' ').toIntOrNull()?.let { fmtp[it] = body.substringAfter(' ', "").trim() }
                }
            }
        }
        finishMedia()
        return SdpInfo(track, if (track == null) unsupported else null, sessionControl)
    }

    private fun parseParameterSets(codec: VideoCodec, fmtp: String): List<ByteArray> {
        val params = fmtp.split(';').mapNotNull { item ->
            val key = item.substringBefore('=').trim().lowercase()
            val value = item.substringAfter('=', "").trim()
            if (key.isEmpty() || value.isEmpty()) null else key to value
        }.toMap()
        val encoded = when (codec) {
            VideoCodec.H264 -> params["sprop-parameter-sets"]?.split(',').orEmpty()
            VideoCodec.H265 -> listOfNotNull(params["sprop-vps"], params["sprop-sps"], params["sprop-pps"])
                .flatMap { it.split(',') }
        }
        return encoded.mapNotNull { value ->
            try {
                Base64.getDecoder().decode(value.trim()).takeIf { it.isNotEmpty() }
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }

    /** 根据 Content-Base / 请求 URL 解析轨道 control 的绝对地址。 */
    fun resolveControl(baseUrl: String, control: String): String = when {
        control.isEmpty() || control == "*" -> baseUrl
        control.startsWith("rtsp://", ignoreCase = true) -> control
        baseUrl.endsWith("/") -> baseUrl + control
        else -> "$baseUrl/$control"
    }
}
