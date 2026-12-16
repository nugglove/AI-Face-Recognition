package com.example.myapplication.perf

import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 基于 Choreographer 的 UI 掉帧粗测。
 *
 * 判定口径：相邻两次 vsync 回调间隔 > 33 ms 记一帧卡顿（60 Hz 下约 2 帧）。
 * 120 Hz 设备若需要严格口径，应把阈值改为 2 * 刷新周期；当前只作为同设备前后对照。
 */
object UiJankMonitor {

    data class Snapshot(
        val totalFrames: Long,
        val jankFrames: Long,
        val ratioPercent: Double
    )

    private const val JANK_THRESHOLD_NS = 33_000_000L

    private val started = AtomicBoolean(false)
    private val totalFrames = AtomicLong(0L)
    private val jankFrames = AtomicLong(0L)

    // 只在主线程回调中访问
    private var lastFrameNs = 0L

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (lastFrameNs != 0L) {
                totalFrames.incrementAndGet()
                if (frameTimeNanos - lastFrameNs > JANK_THRESHOLD_NS) {
                    jankFrames.incrementAndGet()
                }
            }
            lastFrameNs = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        Handler(Looper.getMainLooper()).post {
            Choreographer.getInstance().postFrameCallback(callback)
        }
    }

    fun snapshot(): Snapshot {
        val total = totalFrames.get()
        val jank = jankFrames.get()
        return Snapshot(
            totalFrames = total,
            jankFrames = jank,
            ratioPercent = if (total > 0L) jank * 100.0 / total else 0.0
        )
    }

    fun reset() {
        jankFrames.set(0L)
        totalFrames.set(0L)
    }
}
