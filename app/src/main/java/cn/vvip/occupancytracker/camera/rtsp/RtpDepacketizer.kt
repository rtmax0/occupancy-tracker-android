package cn.vvip.occupancytracker.camera.rtsp

import java.io.ByteArrayOutputStream

/** 一个完整的访问单元（一帧），Annex-B 格式（每个 NAL 前带 00 00 00 01）。 */
class AccessUnit(
    val data: ByteArray,
    val rtpTimestamp: Long,
    val isKeyFrame: Boolean,
)

/**
 * RTP → 访问单元重组，支持 H.264（RFC 6184：单 NAL、STAP-A、FU-A）
 * 与 H.265（RFC 7798：单 NAL、AP、FU）。以 marker 位或时间戳变化作为帧边界。
 * 使用 RTP over TCP，因此不处理乱序与丢包重排。
 */
class RtpDepacketizer(private val codec: VideoCodec) {
    private val buffer = ByteArrayOutputStream(64 * 1024)
    private var currentTimestamp = -1L
    private var keyFrame = false
    private var fragmentOpen = false

    /** 处理一个 RTP 包；若凑齐一帧则返回，否则返回 null。 */
    fun onPacket(packet: ByteArray, offset: Int = 0, length: Int = packet.size - offset): AccessUnit? {
        if (length < 12) return null
        val b0 = packet[offset].toInt() and 0xFF
        if (b0 shr 6 != 2) return null
        val hasPadding = b0 and 0x20 != 0
        val hasExtension = b0 and 0x10 != 0
        val csrcCount = b0 and 0x0F
        val marker = packet[offset + 1].toInt() and 0x80 != 0
        val timestamp = readU32(packet, offset + 4)

        var payloadOffset = offset + 12 + csrcCount * 4
        var end = offset + length
        if (hasExtension) {
            if (payloadOffset + 4 > end) return null
            val extWords = ((packet[payloadOffset + 2].toInt() and 0xFF) shl 8) or (packet[payloadOffset + 3].toInt() and 0xFF)
            payloadOffset += 4 + extWords * 4
        }
        if (hasPadding && end > payloadOffset) end -= packet[end - 1].toInt() and 0xFF
        if (payloadOffset >= end) return null

        var completed: AccessUnit? = null
        if (currentTimestamp != -1L && timestamp != currentTimestamp && buffer.size() > 0) {
            completed = flush()
        }
        currentTimestamp = timestamp

        when (codec) {
            VideoCodec.H264 -> handleH264(packet, payloadOffset, end)
            VideoCodec.H265 -> handleH265(packet, payloadOffset, end)
        }

        if (marker && buffer.size() > 0 && !fragmentOpen) {
            // 时间戳变化与 marker 同时出现的情况极少；优先返回先完成的一帧，当前帧留待下次。
            if (completed == null) completed = flush()
        }
        return completed
    }

    private fun flush(): AccessUnit {
        val unit = AccessUnit(buffer.toByteArray(), currentTimestamp, keyFrame)
        buffer.reset()
        keyFrame = false
        fragmentOpen = false
        return unit
    }

    private fun handleH264(p: ByteArray, start: Int, end: Int) {
        val type = p[start].toInt() and 0x1F
        when (type) {
            in 1..23 -> appendNal(p, start, end, isH264Key(type))
            24 -> { // STAP-A
                var pos = start + 1
                while (pos + 2 <= end) {
                    val size = ((p[pos].toInt() and 0xFF) shl 8) or (p[pos + 1].toInt() and 0xFF)
                    pos += 2
                    if (size == 0 || pos + size > end) break
                    appendNal(p, pos, pos + size, isH264Key(p[pos].toInt() and 0x1F))
                    pos += size
                }
            }
            28 -> { // FU-A
                if (start + 2 > end) return
                val fuHeader = p[start + 1].toInt() and 0xFF
                val nalType = fuHeader and 0x1F
                if (fuHeader and 0x80 != 0) {
                    writeStartCode()
                    buffer.write((p[start].toInt() and 0xE0) or nalType)
                    if (isH264Key(nalType)) keyFrame = true
                    fragmentOpen = true
                }
                if (fragmentOpen) buffer.write(p, start + 2, end - start - 2)
                if (fuHeader and 0x40 != 0) fragmentOpen = false
            }
        }
    }

    private fun handleH265(p: ByteArray, start: Int, end: Int) {
        if (start + 2 > end) return
        val type = (p[start].toInt() shr 1) and 0x3F
        when (type) {
            48 -> { // AP
                var pos = start + 2
                while (pos + 2 <= end) {
                    val size = ((p[pos].toInt() and 0xFF) shl 8) or (p[pos + 1].toInt() and 0xFF)
                    pos += 2
                    if (size < 2 || pos + size > end) break
                    appendNal(p, pos, pos + size, isH265Key((p[pos].toInt() shr 1) and 0x3F))
                    pos += size
                }
            }
            49 -> { // FU
                if (start + 3 > end) return
                val fuHeader = p[start + 2].toInt() and 0xFF
                val nalType = fuHeader and 0x3F
                if (fuHeader and 0x80 != 0) {
                    writeStartCode()
                    buffer.write((p[start].toInt() and 0x81) or (nalType shl 1))
                    buffer.write(p[start + 1].toInt())
                    if (isH265Key(nalType)) keyFrame = true
                    fragmentOpen = true
                }
                if (fragmentOpen) buffer.write(p, start + 3, end - start - 3)
                if (fuHeader and 0x40 != 0) fragmentOpen = false
            }
            else -> if (type < 48) appendNal(p, start, end, isH265Key(type))
        }
    }

    private fun appendNal(p: ByteArray, start: Int, end: Int, key: Boolean) {
        writeStartCode()
        buffer.write(p, start, end - start)
        if (key) keyFrame = true
    }

    private fun writeStartCode() {
        buffer.write(START_CODE, 0, START_CODE.size)
    }

    private fun isH264Key(nalType: Int) = nalType == 5
    private fun isH265Key(nalType: Int) = nalType in 16..21

    private fun readU32(p: ByteArray, o: Int): Long =
        ((p[o].toLong() and 0xFF) shl 24) or ((p[o + 1].toLong() and 0xFF) shl 16) or
            ((p[o + 2].toLong() and 0xFF) shl 8) or (p[o + 3].toLong() and 0xFF)

    companion object {
        val START_CODE = byteArrayOf(0, 0, 0, 1)
    }
}
