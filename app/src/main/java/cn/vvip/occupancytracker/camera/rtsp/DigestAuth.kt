package cn.vvip.occupancytracker.camera.rtsp

import java.security.MessageDigest
import java.util.Base64

/** 解析后的 WWW-Authenticate 质询。 */
data class AuthChallenge(
    val scheme: String,
    val params: Map<String, String>,
) {
    val isDigest: Boolean get() = scheme.equals("Digest", ignoreCase = true)
    val isBasic: Boolean get() = scheme.equals("Basic", ignoreCase = true)

    companion object {
        private val PARAM_REGEX = Regex("(\\w+)\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))")

        fun parse(headerValue: String): AuthChallenge? {
            val trimmed = headerValue.trim()
            val scheme = trimmed.substringBefore(' ').takeIf { it.isNotEmpty() } ?: return null
            val params = PARAM_REGEX.findAll(trimmed.substringAfter(' ', "")).associate { m ->
                m.groupValues[1].lowercase() to (m.groupValues[2].ifEmpty { m.groupValues[3] })
            }
            return AuthChallenge(scheme, params)
        }

        /** 多个质询并存时优先 Digest。 */
        fun choose(headerValues: List<String>): AuthChallenge? {
            val all = headerValues.mapNotNull(::parse)
            return all.firstOrNull { it.isDigest } ?: all.firstOrNull { it.isBasic }
        }
    }
}

/** 生成 RTSP Authorization 头（RFC 2617 Digest/MD5 与 Basic）。 */
class RtspAuthenticator(
    private val username: String,
    private val password: String,
    private val challenge: AuthChallenge,
    private val cnonce: String = "0a4f113b",
) {
    private var nonceCount = 0

    fun authorization(method: String, uri: String): String {
        if (challenge.isBasic) {
            val token = Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
            return "Basic $token"
        }
        val realm = challenge.params["realm"].orEmpty()
        val nonce = challenge.params["nonce"].orEmpty()
        val ha1 = md5("$username:$realm:$password")
        val ha2 = md5("$method:$uri")
        val qop = challenge.params["qop"]?.split(',')?.map { it.trim() }?.firstOrNull { it == "auth" }
        val sb = StringBuilder()
        sb.append("Digest username=\"").append(username).append("\", realm=\"").append(realm)
            .append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uri).append('"')
        if (qop != null) {
            nonceCount++
            val nc = "%08x".format(nonceCount)
            val response = md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
            sb.append(", qop=").append(qop).append(", nc=").append(nc)
                .append(", cnonce=\"").append(cnonce).append("\", response=\"").append(response).append('"')
        } else {
            sb.append(", response=\"").append(md5("$ha1:$nonce:$ha2")).append('"')
        }
        challenge.params["opaque"]?.let { sb.append(", opaque=\"").append(it).append('"') }
        return sb.toString()
    }

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
