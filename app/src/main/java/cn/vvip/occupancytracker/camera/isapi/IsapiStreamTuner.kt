package cn.vvip.occupancytracker.camera.isapi

import cn.vvip.occupancytracker.camera.rtsp.AuthChallenge
import cn.vvip.occupancytracker.camera.rtsp.RtspAuthenticator
import cn.vvip.occupancytracker.camera.rtsp.RtspTarget
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.StreamType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 一路码流的分辨率与帧率。帧率单位与 ISAPI 一致：fps × 100。 */
data class StreamProfile(val width: Int, val height: Int, val frameRate: Int) {
    override fun toString(): String = "$width×$height ${frameRate / 100f} fps"
}

/** 摄像头声明的一路码流可选取值。 */
data class StreamCapabilities(val resolutions: List<Pair<Int, Int>>, val frameRates: List<Int>)

/** 海康 ISAPI 码流配置 XML 的解析、取值选择与改写（纯函数）。 */
object IsapiStreamXml {
    private fun element(xml: String, name: String) = Regex("<$name\\b([^>]*)>\\s*(\\d+)\\s*</$name>").find(xml)

    private fun options(xml: String, name: String): List<Int> {
        val attributes = element(xml, name)?.groupValues?.get(1).orEmpty()
        val opt = Regex("opt=\"([^\"]*)\"").find(attributes)?.groupValues?.get(1).orEmpty()
        return opt.split(',').mapNotNull { it.trim().toIntOrNull() }
    }

    private fun value(xml: String, name: String): Int? = element(xml, name)?.groupValues?.get(2)?.toIntOrNull()

    /** 解析 capabilities 响应。宽、高的可选值按下标一一对应；数量不一致时视为没有可选分辨率。 */
    fun parseCapabilities(xml: String): StreamCapabilities {
        val widths = options(xml, "videoResolutionWidth")
        val heights = options(xml, "videoResolutionHeight")
        val resolutions = if (widths.size == heights.size) widths.zip(heights) else emptyList()
        return StreamCapabilities(resolutions.distinct(), options(xml, "maxFrameRate").distinct())
    }

    fun parseProfile(xml: String): StreamProfile? {
        val width = value(xml, "videoResolutionWidth") ?: return null
        val height = value(xml, "videoResolutionHeight") ?: return null
        val frameRate = value(xml, "maxFrameRate") ?: return null
        return StreamProfile(width, height, frameRate)
    }

    /** 只替换分辨率与帧率三个元素的值，其余配置原样保留。 */
    fun withProfile(xml: String, profile: StreamProfile): String {
        fun replace(source: String, name: String, newValue: Int): String {
            val match = Regex("(<$name\\b[^>]*>)\\s*\\d+\\s*(</$name>)").find(source) ?: return source
            return source.replaceRange(match.range, match.groupValues[1] + newValue + match.groupValues[2])
        }
        return replace(
            replace(replace(xml, "videoResolutionWidth", profile.width), "videoResolutionHeight", profile.height),
            "maxFrameRate", profile.frameRate,
        )
    }

    /**
     * 在摄像头支持的取值里选出最接近需求的码流参数：
     * - 分辨率：优先与模型输入一致（高度允许少 [HEIGHT_PADDING] 行，由填充补齐）；
     *   其次是能覆盖模型输入的最小分辨率；都没有时选缩放到模型输入后有效像素最多的一个。
     * - 帧率：当前帧率已满足时不动；否则取不低于需求的最小值，没有则取最大值。
     */
    fun choose(
        caps: StreamCapabilities,
        current: StreamProfile,
        wantWidth: Int,
        wantHeight: Int,
        wantFrameRate: Int,
    ): StreamProfile {
        val minHeight = wantHeight - HEIGHT_PADDING
        val resolution = caps.resolutions.firstOrNull { (w, h) -> w == wantWidth && h in minHeight..wantHeight }
            ?: caps.resolutions.filter { (w, h) -> w >= wantWidth && h >= minHeight }.minByOrNull { (w, h) -> w.toLong() * h }
            ?: caps.resolutions.maxByOrNull { (w, h) -> minOf(w.toFloat() / wantWidth, h.toFloat() / wantHeight) }
            ?: (current.width to current.height)
        val frameRate = if (current.frameRate >= wantFrameRate) {
            current.frameRate
        } else {
            caps.frameRates.filter { it >= wantFrameRate }.minOrNull() ?: caps.frameRates.maxOrNull() ?: current.frameRate
        }
        return StreamProfile(resolution.first, resolution.second, frameRate)
    }

    /** 模型输入高度按 32 对齐（如 544），常见码流高度为 540，差值由上下填充补齐。 */
    private const val HEIGHT_PADDING = 8
}

/** 码流自动适配失败；[message] 不含任何凭据。 */
class IsapiException(message: String) : IOException(message)

/** 一次适配的结果，[summary] 用于日志，不含任何凭据。 */
class StreamTuneOutcome(val changed: Boolean, val summary: String)

/**
 * 通过海康 ISAPI 把当前绑定的那一路码流调整到识别需要的分辨率与帧率，免去人工到摄像头上改配置。
 * 只支持 Digest 认证；密码仅用于计算 Authorization 头。任何失败都只影响这次适配，不影响取流。
 */
class IsapiStreamTuner(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val baseUrl: (CameraConfig) -> String = { "http://${it.host.trim()}" },
) {
    fun tune(config: CameraConfig, wantWidth: Int, wantHeight: Int, wantFps: Int): StreamTuneOutcome {
        val channel = channelId(config) ?: return StreamTuneOutcome(false, "码流不是海康标准路径，未自动适配")
        if (!RtspTarget.isValidHost(config.host.trim())) throw IsapiException("摄像头地址无效")
        val session = Session(baseUrl(config), config.username, config.password)
        val path = "/ISAPI/Streaming/channels/$channel"
        val caps = IsapiStreamXml.parseCapabilities(session.call("GET", "$path/capabilities", null))
        val currentXml = session.call("GET", path, null)
        val current = IsapiStreamXml.parseProfile(currentXml) ?: throw IsapiException("无法解析摄像头码流配置")
        val target = IsapiStreamXml.choose(caps, current, wantWidth, wantHeight, wantFps * 100)
        val supported = "通道 $channel 支持分辨率 " + caps.resolutions.joinToString(",") { "${it.first}×${it.second}" } +
            "，帧率 " + caps.frameRates.joinToString(",") { (it / 100f).toString() }
        if (target == current) return StreamTuneOutcome(false, "码流保持 $current（$supported）")
        session.call("PUT", path, IsapiStreamXml.withProfile(currentXml, target))
        return StreamTuneOutcome(true, "码流由 $current 调整为 $target（$supported）")
    }

    /** 由取流路径得到 ISAPI 通道号（如 101、102）；自定义完整地址或非海康路径返回 null。 */
    internal fun channelId(config: CameraConfig): String? {
        if (config.fullUrlOverride.isNotBlank()) return null
        val path = if (config.streamType == StreamType.CUSTOM) config.customPath else config.streamType.defaultPath.orEmpty()
        return CHANNEL_PATH.find(path.trim())?.groupValues?.get(1)
    }

    private inner class Session(private val base: String, private val username: String, private val password: String) {
        private var authenticator: RtspAuthenticator? = null

        fun call(method: String, path: String, body: String?): String {
            for (attempt in 0..1) {
                val request = Request.Builder().url(base + path).method(method, body?.toRequestBody(XML))
                authenticator?.let { request.header("Authorization", it.authorization(method, path)) }
                httpClient.newCall(request.build()).execute().use { response ->
                    when {
                        response.code == 401 && attempt == 0 -> {
                            val challenge = AuthChallenge.choose(response.headers("WWW-Authenticate"))
                            if (challenge == null || !challenge.isDigest) throw IsapiException("摄像头未提供 Digest 认证")
                            authenticator = RtspAuthenticator(username, password, challenge)
                        }
                        response.code == 401 -> throw IsapiException("摄像头拒绝了账号或密码")
                        !response.isSuccessful -> throw IsapiException("摄像头返回 HTTP ${response.code}（$method $path）")
                        else -> return response.body.string()
                    }
                }
            }
            throw IsapiException("摄像头认证失败")
        }
    }

    private companion object {
        val XML = "application/xml".toMediaType()
        val CHANNEL_PATH = Regex("(?i)^/?Streaming/Channels/(\\d+)$")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
    }
}
