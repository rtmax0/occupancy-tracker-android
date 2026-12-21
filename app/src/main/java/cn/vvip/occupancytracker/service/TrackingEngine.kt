package cn.vvip.occupancytracker.service

import cn.vvip.occupancytracker.diagnostics.quietly
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import cn.vvip.occupancytracker.camera.CameraError
import cn.vvip.occupancytracker.camera.CameraSource
import cn.vvip.occupancytracker.camera.CameraStatus
import cn.vvip.occupancytracker.camera.FrameSink
import cn.vvip.occupancytracker.camera.isapi.IsapiStreamTuner
import cn.vvip.occupancytracker.data.settings.SettingsRepository
import cn.vvip.occupancytracker.diagnostics.AppLog
import cn.vvip.occupancytracker.diagnostics.DeviceInfo
import cn.vvip.occupancytracker.domain.AppSettings
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.DetectionResult
import cn.vvip.occupancytracker.domain.DetectorBackend
import cn.vvip.occupancytracker.domain.DetectorState
import cn.vvip.occupancytracker.domain.DetectorStatus
import cn.vvip.occupancytracker.domain.OccupancyState
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.domain.StorageState
import cn.vvip.occupancytracker.domain.TrackerState
import cn.vvip.occupancytracker.domain.TrackingTuning
import cn.vvip.occupancytracker.inference.DetectorLoadResult
import cn.vvip.occupancytracker.inference.PersonDetector
import cn.vvip.occupancytracker.occupancy.OccupancyRecorder
import cn.vvip.occupancytracker.occupancy.OccupancyRepository
import cn.vvip.occupancytracker.occupancy.OccupancySampler
import cn.vvip.occupancytracker.occupancy.RecordBinding
import cn.vvip.occupancytracker.reporting.ReportingService
import cn.vvip.occupancytracker.reporting.UpstreamClient
import cn.vvip.occupancytracker.reporting.UpstreamResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.concurrent.thread

/** 摄像头连接测试结果。 */
data class CameraTestResult(
    val success: Boolean,
    val error: CameraError? = null,
    val message: String,
    val codec: String? = null,
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * 采集引擎：协调摄像头、解码、AI 推理、每秒统计、本地持久化与上报的生命周期，
 * 并维护全应用唯一的运行状态 [state]。
 *
 * 引擎与 Activity 无关，由前台服务 [TrackingService] 启动和停止；界面只读取状态和发出指令，
 * 不会另行创建摄像头连接或推理实例。
 */
class TrackingEngine(
    private val appContext: Context,
    private val settings: SettingsRepository,
    private val repository: OccupancyRepository,
    private val upstreamClient: UpstreamClient,
    private val cameraSource: CameraSource,
    private val detectorLoader: () -> DetectorLoadResult,
    private val tuning: TrackingTuning = TrackingTuning.DEFAULT,
    private val streamTuner: IsapiStreamTuner? = null,
) {
    private val _state = MutableStateFlow(TrackerState())
    val state: StateFlow<TrackerState> = _state.asStateFlow()

    val previewHub = PreviewHub(tuning.previewMaxWidth)

    private val lifecycleMutex = Mutex()
    private var scope: CoroutineScope? = null
    private val trialConfig = MutableStateFlow<CameraConfig?>(null)
    /** 引擎已观察到的“已保存摄像头配置”，用于保存后无缝结束试连。 */
    private val savedCamera = MutableStateFlow<CameraConfig?>(null)
    /** 摄像头源当前实际使用的连接参数；null 表示未取流。 */
    private val appliedKey = MutableStateFlow<List<Any?>?>(null)
    private val sampler = OccupancySampler()

    private val reporting = ReportingService(
        repository = repository,
        client = upstreamClient,
        serverConfig = { effectiveServer(settings.current()) },
    )

    @Volatile private var frameSlot: LatestFrameSlot? = null
    @Volatile private var detectorThread: Thread? = null
    @Volatile private var detectorRunning = false
    @Volatile private var lastPreviewAt = 0L
    @Volatile private var nextSampleAt = 0L
    private val recentCounts = ArrayDeque<Pair<Long, Int>>()

    private val frameSink = FrameSink { frame ->
        val now = frame.elapsedRealtimeMs
        if (previewHub.hasViewers && now - lastPreviewAt >= 1000L / tuning.previewMaxFps) {
            lastPreviewAt = now
            previewHub.render(frame)
        }
        val slot = frameSlot
        // 按固定节拍采样并容忍半个周期的到达抖动：码流帧率与采样率相同时逐帧采样，
        // 不会因为某一帧早到几十毫秒而被跳过、使实际采样率减半。
        val interval = 1000L / tuning.inferenceSamplesPerSecond
        if (slot != null && now >= nextSampleAt - interval / 2) {
            nextSampleAt = if (now - nextSampleAt > interval) now + interval else nextSampleAt + interval
            slot.offer(frame)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _state.update { it.copy(networkAvailable = true) }
            // 网络恢复：立即尝试补报，并让摄像头跳过退避等待。
            reporting.trigger()
            if (_state.value.camera.status == CameraStatus.RECONNECTING) cameraSource.reconnectNow()
        }

        override fun onLost(network: Network) {
            val cm = appContext.getSystemService(ConnectivityManager::class.java)
            _state.update { it.copy(networkAvailable = cm?.activeNetwork != null) }
        }
    }

    /** 启动采集。重复调用无副作用，保证只有一套摄像头连接与推理实例。 */
    suspend fun start() = lifecycleMutex.withLock {
        if (scope != null) return@withLock
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = newScope
        _state.update {
            TrackerState(running = true, startedAtElapsedMs = SystemClock.elapsedRealtime(), detector = DetectorState(DetectorStatus.LOADING))
        }
        AppLog.i("采集引擎启动")

        newScope.launch { runCameraSupervisor() }
        newScope.launch { cameraSource.state.collectLatest(::onCameraState) }
        newScope.launch(Dispatchers.IO) { loadDetector() }
        newScope.launch { runRecorder() }
        newScope.launch { reporting.runLoop() }
        newScope.launch { reporting.state.collectLatest { r -> _state.update { it.copy(reporting = r) } } }
        newScope.launch { observePendingCount() }
        newScope.launch { settings.settings.map(::effectiveServer).distinctUntilChanged().collectLatest { reporting.trigger() } }
        newScope.launch(Dispatchers.IO) { runMaintenance() }
        quietly {
            appContext.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    /** 停止采集并释放全部资源。 */
    suspend fun stop() = lifecycleMutex.withLock {
        val current = scope ?: return@withLock
        scope = null
        AppLog.i("采集引擎停止")
        quietly {
            appContext.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
        }
        current.coroutineContext[Job]?.cancelAndJoin()
        withContext(Dispatchers.IO) {
            cameraSource.stop()
            stopDetectorThread()
        }
        trialConfig.value = null
        previewHub.clear()
        sampler.reset()
        _state.value = TrackerState()
    }

    /** 跳过退避等待，立即重连摄像头。 */
    fun reconnectCamera() = cameraSource.reconnectNow()

    /**
     * 用候选配置做真实的连接测试：完成 RTSP 认证、取流并解码出至少一帧才算成功。
     * 测试期间采集切换到候选配置（同一时刻仍只有一路连接），且不记录统计数据；
     * 测试后画面保持，供配置页面预览。调用 [endTrial] 后恢复已保存的配置。
     */
    suspend fun testCamera(candidate: CameraConfig): CameraTestResult {
        if (scope == null) return CameraTestResult(false, message = "采集服务未运行，无法测试")
        trialConfig.value = candidate
        _state.update { it.copy(trialActive = true) }
        // 等待摄像头源切换到候选配置并得出明确结果：出画面，或出现失败原因。
        val outcome = withTimeoutOrNull(CAMERA_TEST_TIMEOUT_MS) {
            appliedKey.first { it == candidate.connectionKey() }
            cameraSource.state.first { it.isStreaming || (it.status == CameraStatus.RECONNECTING && it.error != null) }
        }
        return when {
            outcome == null -> CameraTestResult(false, CameraError.TIMEOUT, CameraError.TIMEOUT.message)
            outcome.isStreaming -> CameraTestResult(
                true, message = "连接成功：${outcome.codec} ${outcome.width}×${outcome.height}",
                codec = outcome.codec, width = outcome.width, height = outcome.height,
            )
            else -> CameraTestResult(false, outcome.error, outcome.errorText ?: "连接失败")
        }
    }

    /** 结束试连，恢复为已保存的摄像头配置。 */
    fun endTrial() {
        trialConfig.value = null
        _state.update { it.copy(trialActive = false) }
    }

    /**
     * 候选配置已保存后结束试连。先等引擎观察到新配置再撤销试连，
     * 这样连接参数前后一致，已建立的取流连接不会被打断。
     */
    suspend fun endTrialAfterSave(saved: CameraConfig) {
        withTimeoutOrNull(2_000) { savedCamera.first { it == saved } }
        endTrial()
    }

    /** 用候选配置测试上游服务器连接，不保存、不影响当前上报。 */
    suspend fun testServer(candidate: ServerConfig): UpstreamResult<Unit> = upstreamClient.testConnection(candidate)

    /** 配置保存后调用：立即尝试上报。 */
    fun notifyServerChanged() = reporting.trigger()

    // ---- 摄像头 ----

    private suspend fun runCameraSupervisor() {
        val saved = settings.settings.map { it.camera }.distinctUntilChanged()
        combine(saved, trialConfig) { savedConfig, trial ->
            savedCamera.value = savedConfig
            trial ?: savedConfig
        }
            .distinctUntilChanged { a, b -> a?.connectionKey() == b?.connectionKey() }
            .collectLatest { desired ->
                withContext(Dispatchers.IO) {
                    appliedKey.value = null
                    frameSlot?.clear()
                    sampler.reset()
                    previewHub.clear()
                    if (desired == null) {
                        cameraSource.stop()
                    } else {
                        alignCameraStream(desired)
                        cameraSource.start(desired, frameSink)
                    }
                    appliedKey.value = desired?.connectionKey()
                }
            }
    }

    /** 取流前把摄像头码流调整到识别需要的分辨率与帧率；失败只记录日志，按摄像头现有码流继续。 */
    private fun alignCameraStream(config: CameraConfig) {
        val tuner = streamTuner ?: return
        try {
            val outcome = tuner.tune(config, tuning.streamWidth, tuning.streamHeight, tuning.streamFps)
            AppLog.i("摄像头" + outcome.summary)
        } catch (e: java.io.IOException) {
            AppLog.i("摄像头码流自动适配未生效：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 决定是否需要重建连接的字段：名称等展示信息变化不会打断取流。 */
    private fun CameraConfig.connectionKey() =
        listOf(host, port, username, password, streamType, customPath, fullUrlOverride)

    private fun onCameraState(camera: cn.vvip.occupancytracker.camera.CameraState) {
        if (!camera.isStreaming) {
            // 画面中断：当前人数立即失效，避免界面继续显示旧数字。
            synchronized(recentCounts) { recentCounts.clear() }
            previewHub.clear()
            _state.update { it.copy(camera = camera, occupancy = it.occupancy.copy(current = null, detections = emptyList())) }
        } else {
            _state.update { it.copy(camera = camera) }
        }
    }

    // ---- AI 推理 ----

    private fun loadDetector() {
        val result = try {
            detectorLoader()
        } catch (e: Throwable) {
            AppLog.w("检测器加载异常", e)
            DetectorLoadResult(null, "模型加载异常", null)
        }
        val detector = result.detector
        if (detector == null) {
            _state.update {
                it.copy(detector = DetectorState(DetectorStatus.LOAD_FAILED, DetectorBackend.NONE, result.failureMessage, result.npuNote))
            }
            return
        }
        if (scope == null) {
            detector.close()
            return
        }
        AppLog.i("推理后端：${detector.backend.label}")
        _state.update { it.copy(detector = DetectorState(DetectorStatus.READY, detector.backend, npuNote = result.npuNote)) }
        detectorRunning = true
        val worker = thread(start = false, name = "person-detector", isDaemon = true) { runDetector(detector) }
        detectorThread = worker
        worker.start()
    }

    /** 当前线程是否仍是有效的推理线程（停止后重新启动时，旧线程据此退出）。 */
    private fun isDetectorActive() = detectorRunning && detectorThread === Thread.currentThread()

    /**
     * 推理线程主循环。检测器连续失败或抛出任何异常（含 Error）后关闭并重新加载，
     * 重新加载失败则按退避间隔继续重试；期间人数保持为空，不会沿用旧值。
     */
    private fun runDetector(first: PersonDetector) {
        var detector: PersonDetector? = first
        var retryDelayMs = DETECTOR_RELOAD_MIN_DELAY_MS
        while (isDetectorActive()) {
            val current = detector ?: run {
                val deadline = SystemClock.elapsedRealtime() + retryDelayMs
                while (isDetectorActive() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
                if (!isDetectorActive()) return
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(DETECTOR_RELOAD_MAX_DELAY_MS)
                reloadDetector()
            } ?: continue
            detector = null
            val slot = LatestFrameSlot(current.inputWidth, current.inputHeight)
            frameSlot = slot
            val worked = try {
                runInference(current, slot)
            } catch (e: Throwable) {
                AppLog.w("推理线程异常", e)
                markInferenceFailed(e.message ?: e.javaClass.simpleName)
                false
            } finally {
                if (frameSlot === slot) frameSlot = null
                quietly { current.close() }
            }
            if (worked) retryDelayMs = DETECTOR_RELOAD_MIN_DELAY_MS
        }
    }

    /** 重新加载检测器；失败返回 null，状态保持为推理失败。 */
    private fun reloadDetector(): PersonDetector? {
        val result = try {
            detectorLoader()
        } catch (e: Throwable) {
            AppLog.w("检测器重新加载异常", e)
            return null
        }
        val detector = result.detector
        if (detector == null) {
            AppLog.limited("detector-reload") { "检测器重新加载失败：${result.failureMessage}" }
            return null
        }
        AppLog.i("检测器已重新加载，推理后端：${detector.backend.label}")
        _state.update { it.copy(detector = DetectorState(DetectorStatus.READY, detector.backend, npuNote = result.npuNote)) }
        return detector
    }

    private fun markInferenceFailed(message: String?) {
        _state.update {
            it.copy(
                detector = it.detector.copy(status = DetectorStatus.INFERENCE_FAILED, message = message, inferenceFps = 0f),
                occupancy = it.occupancy.copy(current = null, detections = emptyList()),
            )
        }
    }

    /** 持续推理直到停止或连续失败；返回本轮是否有过成功的推理。 */
    private fun runInference(detector: PersonDetector, slot: LatestFrameSlot): Boolean {
        var worked = false
        var consecutiveFailures = 0
        var windowStart = SystemClock.elapsedRealtime()
        var inferencesInWindow = 0
        while (isDetectorActive()) {
            val frame = slot.take(500)
            val now = SystemClock.elapsedRealtime()
            if (now - windowStart >= 1_000) {
                val fps = inferencesInWindow * 1000f / (now - windowStart)
                inferencesInWindow = 0
                windowStart = now
                _state.update { if (it.detector.inferenceFps == fps) it else it.copy(detector = it.detector.copy(inferenceFps = fps)) }
            }
            if (frame == null) continue
            // 等待过久的帧不再处理，保证结果对应的是近期画面。
            if (now - frame.frameElapsedMs > tuning.staleFrameMs) continue
            try {
                val detections = detector.detect(frame.rgb, frame.letterbox)
                val inferenceMs = SystemClock.elapsedRealtime() - now
                inferencesInWindow++
                consecutiveFailures = 0
                worked = true
                onDetection(DetectionResult(frame.frameEpochMs, detections, inferenceMs, detector.backend))
            } catch (e: Exception) {
                consecutiveFailures++
                AppLog.limited("detector-failure") { "推理失败：${e.message}" }
                if (consecutiveFailures >= MAX_DETECTOR_FAILURES) {
                    markInferenceFailed(e.message)
                    return worked
                }
            }
        }
        return worked
    }

    private fun onDetection(result: DetectionResult) {
        // 摄像头已不在出画面状态时到达的结果属于过期画面，直接丢弃。
        if (!_state.value.camera.isStreaming) return
        sampler.add(result.frameEpochMs, result.count)
        val now = SystemClock.elapsedRealtime()
        val smoothed = synchronized(recentCounts) {
            recentCounts.addLast(now to result.count)
            while (recentCounts.size > DISPLAY_WINDOW_SIZE || now - recentCounts.first().first > DISPLAY_WINDOW_MS) {
                recentCounts.removeFirst()
            }
            val sorted = recentCounts.map { it.second }.sorted()
            sorted[(sorted.size - 1) / 2]
        }
        _state.update {
            it.copy(
                detector = it.detector.copy(status = DetectorStatus.READY, message = null, lastInferenceMs = result.inferenceMs),
                occupancy = OccupancyState(current = smoothed, lastValidAtMs = System.currentTimeMillis(), detections = result.detections),
            )
        }
    }

    private fun stopDetectorThread() {
        frameSlot = null
        detectorRunning = false
        detectorThread?.let { quietly { it.join(3_000) } }
        detectorThread = null
    }

    // ---- 每秒统计 ----

    private suspend fun runRecorder() {
        val recorder = OccupancyRecorder(sampler, repository, tuning.secondCloseGraceMs) { reporting.trigger() }
        guardStorage { recorder.recoverOnStart(System.currentTimeMillis()) }
        var lastValidElapsed = 0L
        var lastSeenValidAt: Long? = null
        while (currentCoroutineIsActive()) {
            // 对齐到下一个整秒之后少许，逐秒收口。
            val nowMs = System.currentTimeMillis()
            delay(1000 - nowMs % 1000 + 20)
            val current = settings.current()
            val snapshot = _state.value
            val binding = if (snapshot.trialActive) null else bindingOf(current)
            guardStorage { recorder.tick(System.currentTimeMillis(), binding, snapshot.detector.backend) }

            // 有效识别结果过期后，当前人数显示为 “--”。
            val elapsed = SystemClock.elapsedRealtime()
            if (snapshot.occupancy.lastValidAtMs != lastSeenValidAt) {
                lastSeenValidAt = snapshot.occupancy.lastValidAtMs
                lastValidElapsed = elapsed
            }
            if (snapshot.occupancy.current != null && elapsed - lastValidElapsed > tuning.resultExpiryMs) {
                synchronized(recentCounts) { recentCounts.clear() }
                _state.update { it.copy(occupancy = it.occupancy.copy(current = null, detections = emptyList())) }
            }
        }
    }

    private suspend fun currentCoroutineIsActive(): Boolean = currentCoroutineContext().isActive

    /** 写库失败不能中断采集：记录故障并继续。 */
    private suspend fun guardStorage(block: suspend () -> Unit) {
        try {
            block()
            if (_state.value.storage.writeError != null) {
                _state.update { it.copy(storage = it.storage.copy(writeError = null)) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.limited("storage-write") { "本地缓存写入失败：${e.javaClass.simpleName}" }
            _state.update { it.copy(storage = it.storage.copy(writeError = e.javaClass.simpleName)) }
        }
    }

    private fun bindingOf(current: AppSettings): RecordBinding? {
        val camera = current.camera ?: return null
        return RecordBinding(
            serverUrl = current.effectiveServerUrl,
            connectionId = current.server?.connectionId.orEmpty(),
            cameraId = camera.cameraId,
        )
    }

    // ---- 上报与维护 ----

    private fun effectiveServer(current: AppSettings): ServerConfig? {
        val server = current.server ?: return null
        val config = server.copy(serverUrl = current.effectiveServerUrl)
        return config.takeIf { it.isComplete }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun observePendingCount() {
        settings.settings.map(::effectiveServer)
            .map { it?.let { s -> s.serverUrl to s.connectionId } }
            .distinctUntilChanged()
            .flatMapLatest { key -> if (key == null) flowOf(0) else repository.observePendingCount(key.first, key.second) }
            .collectLatest { count -> _state.update { it.copy(pendingMinutes = count) } }
    }

    private suspend fun runMaintenance() {
        while (currentCoroutineIsActive()) {
            try {
                val removed = repository.purge(System.currentTimeMillis())
                if (removed > 0) AppLog.i("按保留策略清理了 $removed 条历史记录")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("清理历史记录失败", e)
            }
            val free = DeviceInfo.freeBytes(appContext.filesDir ?: File("/data"))
            _state.update { it.copy(storage = it.storage.copy(freeBytes = free, low = free in 0 until LOW_STORAGE_BYTES)) }
            delay(MAINTENANCE_INTERVAL_MS)
        }
    }

    /** 供 Service.onDestroy 等无法挂起的场景使用。 */
    fun stopBlocking() = runBlocking { stop() }

    private companion object {
        const val CAMERA_TEST_TIMEOUT_MS = 25_000L
        const val MAX_DETECTOR_FAILURES = 5
        const val DETECTOR_RELOAD_MIN_DELAY_MS = 5_000L
        const val DETECTOR_RELOAD_MAX_DELAY_MS = 60_000L
        const val DISPLAY_WINDOW_SIZE = 5
        const val DISPLAY_WINDOW_MS = 1_500L
        const val LOW_STORAGE_BYTES = 200L * 1024 * 1024
        const val MAINTENANCE_INTERVAL_MS = 60L * 60 * 1000
    }
}
