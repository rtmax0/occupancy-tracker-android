package cn.vvip.occupancytracker.camera

import cn.vvip.occupancytracker.diagnostics.quietly
import android.os.SystemClock
import cn.vvip.occupancytracker.camera.rtsp.RtpDepacketizer
import cn.vvip.occupancytracker.camera.rtsp.RtspClient
import cn.vvip.occupancytracker.camera.rtsp.RtspTarget
import cn.vvip.occupancytracker.camera.rtsp.VideoCodec
import cn.vvip.occupancytracker.diagnostics.AppLog
import cn.vvip.occupancytracker.domain.CameraConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * RTSP over TCP 摄像头源：一个采集线程负责连接、取流、解码，
 * 断流或出错后按指数退避自动重连，直到 [stop]。
 */
class RtspCameraSource(
    private val streamStallTimeoutMs: Int = 10_000,
    private val decoderFactory: (VideoCodec, List<ByteArray>) -> VideoDecoder = ::MediaCodecVideoDecoder,
) : CameraSource {
    private val _state = MutableStateFlow(CameraState())
    override val state: StateFlow<CameraState> = _state.asStateFlow()

    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var worker: Worker? = null

    override fun start(config: CameraConfig, sink: FrameSink) {
        stop()
        lock.withLock {
            _state.value = CameraState(status = CameraStatus.CONNECTING)
            worker = Worker(config, sink).also { it.start() }
        }
    }

    override fun stop() {
        val current = lock.withLock {
            val w = worker
            worker = null
            w?.requestStop()
            wake.signalAll()
            w
        }
        current?.join()
        _state.value = CameraState()
    }

    override fun reconnectNow() {
        lock.withLock {
            worker?.skipBackoff = true
            worker?.interruptSession()
            wake.signalAll()
        }
    }

    private inner class Worker(private val config: CameraConfig, private val sink: FrameSink) {
        @Volatile private var running = true
        @Volatile private var client: RtspClient? = null
        @Volatile var skipBackoff = false
        private val backoff = Backoff()
        private lateinit var workerThread: Thread

        fun start() {
            workerThread = thread(name = "camera-source", isDaemon = true) { loop() }
        }

        fun requestStop() {
            running = false
            interruptSession()
        }

        fun interruptSession() {
            quietly { client?.close() }
        }

        fun join() {
            quietly { workerThread.join(3_000) }
        }

        private fun publish(transform: (CameraState) -> CameraState) {
            // 已被停止或替换的线程不得再改写状态。
            if (running) _state.update(transform)
        }

        private fun loop() {
            while (running) {
                try {
                    runSession()
                } catch (e: CameraException) {
                    if (!running) break
                    val manual = skipBackoff
                    if (!manual) {
                        AppLog.limited("camera-error-${e.error}") { "摄像头会话结束：${e.error.message}" }
                    }
                    publish {
                        it.copy(
                            status = CameraStatus.RECONNECTING,
                            error = if (manual) it.error else e.error,
                            errorDetail = if (manual) it.errorDetail else e.detail,
                            failedAttempts = it.failedAttempts + if (manual) 0 else 1,
                            fps = 0f,
                        )
                    }
                } catch (e: Exception) {
                    if (!running) break
                    AppLog.w("摄像头会话异常", e)
                    publish { it.copy(status = CameraStatus.RECONNECTING, error = CameraError.PROTOCOL, errorDetail = null, failedAttempts = it.failedAttempts + 1, fps = 0f) }
                }
                if (!running) break
                val delayMs = if (skipBackoff) 0L else backoff.nextDelayMs()
                skipBackoff = false
                lock.withLock {
                    var remaining = delayMs * 1_000_000L
                    while (running && !skipBackoff && remaining > 0) remaining = wake.awaitNanos(remaining)
                }
                if (skipBackoff) {
                    skipBackoff = false
                    backoff.reset()
                }
            }
        }

        private fun runSession() {
            val target = RtspTarget.from(config)
            val rtsp = RtspClient(target, readTimeoutMs = streamStallTimeoutMs)
            client = rtsp
            var decoder: VideoDecoder? = null
            try {
                if (!running) return
                rtsp.connect()
                val description = rtsp.describe()
                val track = description.track
                val videoDecoder = decoderFactory(track.codec, track.parameterSets)
                decoder = videoDecoder
                rtsp.setup(description)
                rtsp.play(description)

                val depacketizer = RtpDepacketizer(track.codec)
                val keepAliveIntervalMs = (rtsp.sessionTimeoutSeconds * 1000L / 2).coerceIn(5_000, 25_000)
                var lastKeepAlive = SystemClock.elapsedRealtime()
                val playStartedAt = lastKeepAlive
                var lastFrameAt = 0L
                var waitingForKeyFrame = true
                var framesInWindow = 0
                var windowStart = lastKeepAlive
                var streaming = false
                val lagTracker = StreamLagTracker()
                var behind = false

                val onFrame: (VideoFrame) -> Unit = { frame ->
                    lastFrameAt = frame.elapsedRealtimeMs
                    framesInWindow++
                    if (!streaming) {
                        streaming = true
                        backoff.reset()
                        publish {
                            CameraState(
                                status = CameraStatus.STREAMING,
                                codec = track.codec.label,
                                decoderName = videoDecoder.name,
                                width = frame.width,
                                height = frame.height,
                            )
                        }
                        AppLog.i("摄像头已出画面：${track.codec.label} ${frame.width}x${frame.height}，解码器 ${videoDecoder.name}")
                    }
                    // 处理落后于实时时只解码不转换，尽快追上码流；宁可少处理几帧，也不让画面延迟累积。
                    if (!behind) sink.onFrame(frame)
                }

                while (running) {
                    val packet = rtsp.readVideoPacket()
                    val unit = depacketizer.onPacket(packet)
                    val now = SystemClock.elapsedRealtime()
                    if (unit != null) {
                        if (waitingForKeyFrame && unit.isKeyFrame) waitingForKeyFrame = false
                        val lagMs = lagTracker.onFrame(unit.rtpTimestamp, now)
                        behind = lagMs > MAX_LAG_MS
                        if (behind) AppLog.limited("camera-lag") { "画面处理落后于实时约 ${lagMs} 毫秒，暂时跳过部分帧以追赶" }
                        if (!waitingForKeyFrame) videoDecoder.decode(unit, onFrame)
                    }
                    if (now - lastKeepAlive >= keepAliveIntervalMs) {
                        rtsp.sendKeepAlive()
                        lastKeepAlive = now
                    }
                    if (now - windowStart >= 1_000) {
                        val fps = framesInWindow * 1000f / (now - windowStart)
                        framesInWindow = 0
                        windowStart = now
                        if (streaming) publish { if (it.isStreaming) it.copy(fps = fps) else it }
                    }
                    // 持续收到数据却解不出画面：判定为解码失败。
                    val reference = if (lastFrameAt == 0L) playStartedAt else lastFrameAt
                    if (now - reference > streamStallTimeoutMs) {
                        throw CameraException(CameraError.DECODE_FAILED, "收到视频数据但超过 ${streamStallTimeoutMs / 1000} 秒未能解码出画面")
                    }
                }
            } finally {
                client = null
                quietly { decoder?.close() }
                rtsp.close()
            }
        }
    }

    private companion object {
        /** 落后超过该时长即认为处理跟不上码流。 */
        const val MAX_LAG_MS = 400L
    }
}
