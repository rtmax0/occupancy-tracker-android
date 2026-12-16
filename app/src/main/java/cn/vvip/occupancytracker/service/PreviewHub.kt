package cn.vvip.occupancytracker.service

import android.graphics.Bitmap
import cn.vvip.occupancytracker.camera.VideoFrame
import cn.vvip.occupancytracker.inference.FrameConverter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * 预览画面的共享出口。采集线程把帧写入后台位图再与前台位图交换，全程只复用两张位图；
 * 没有界面在观看时不做任何转换，识别照常进行。
 */
class PreviewHub(private val maxWidth: Int) {
    private val viewers = AtomicInteger(0)
    private val lock = Any()
    private var front: Bitmap? = null
    private var back: Bitmap? = null

    private val _frameSeq = MutableStateFlow(0L)
    /** 每输出一帧预览自增一次，界面据此触发重绘。 */
    val frameSeq: StateFlow<Long> = _frameSeq.asStateFlow()

    val hasViewers: Boolean get() = viewers.get() > 0

    fun addViewer() {
        viewers.incrementAndGet()
    }

    fun removeViewer() {
        if (viewers.decrementAndGet() <= 0) viewers.set(0)
    }

    /** 最新一帧预览位图；没有画面时为 null。 */
    fun currentFrame(): Bitmap? = synchronized(lock) { front }

    /** 采集线程调用：把一帧渲染为预览位图。 */
    fun render(frame: VideoFrame) {
        val scale = if (frame.width > maxWidth) maxWidth.toFloat() / frame.width else 1f
        val w = (frame.width * scale).toInt().coerceAtLeast(2)
        val h = (frame.height * scale).toInt().coerceAtLeast(2)
        var target = synchronized(lock) { back }
        if (target == null || target.width != w || target.height != h) {
            target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        if (!FrameConverter.toBitmap(frame, target)) return
        synchronized(lock) {
            back = front
            front = target
        }
        _frameSeq.value++
    }

    /** 画面不再有效（断流、切换摄像头）时清空，避免界面停留在陈旧画面上。 */
    fun clear() {
        synchronized(lock) {
            front = null
            back = null
        }
        _frameSeq.value++
    }
}
