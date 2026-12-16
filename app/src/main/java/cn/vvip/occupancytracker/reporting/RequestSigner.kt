package cn.vvip.occupancytracker.reporting

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * provisional 协议的请求签名：Secret 本身不随请求发送。
 *
 * signature = hex(HMAC-SHA256(secret, "METHOD\nPATH\nTIMESTAMP\nSHA256_HEX(body)"))
 */
object RequestSigner {
    fun sign(secret: String, method: String, path: String, timestampEpochSecond: Long, body: ByteArray): String {
        val canonical = "${method.uppercase()}\n$path\n$timestampEpochSecond\n${sha256Hex(body)}"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(canonical.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun sha256Hex(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).toHex()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
