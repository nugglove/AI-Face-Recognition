package com.example.myapplication.sync

import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 主进程内的帧准入控制（生产者-消费者并发额度）。
 *
 * 许可数 = 允许同时在途的帧任务数。tryEnter() 拿不到许可时调用方应丢帧并关闭 ImageProxy。
 * exit() 必须与成功 tryEnter() 一一对应，调用方放在 finally 中。
 *
 * 注意：这里是 Java/Kotlin 的线程级 Semaphore，只在主进程内部协调线程，不是跨进程共享信号量。
 */
class FrameGate(val permits: Int) {

    init {
        require(permits > 0) { "permits 必须大于 0" }
    }

    data class Snapshot(
        val permits: Int,
        val availablePermits: Int,
        val inFlight: Int,
        val entered: Long,
        val processed: Long,
        val dropped: Long
    ) {
        val dropRatePercent: Double
            get() {
                val total = entered + dropped
                return if (total > 0L) dropped * 100.0 / total else 0.0
            }
    }

    private val semaphore = Semaphore(permits, true)
    private val inFlight = AtomicInteger(0)
    private val entered = AtomicLong(0)
    private val processed = AtomicLong(0)
    private val dropped = AtomicLong(0)

    fun tryEnter(): Boolean {
        if (!semaphore.tryAcquire()) {
            dropped.incrementAndGet()
            return false
        }
        inFlight.incrementAndGet()
        entered.incrementAndGet()
        return true
    }

    fun exit() {
        inFlight.decrementAndGet()
        processed.incrementAndGet()
        semaphore.release()
    }

    /** 已拿到许可但任务最终没有进入推理（提交被拒、图像转换失败等）时调用。 */
    fun abort() {
        inFlight.decrementAndGet()
        dropped.incrementAndGet()
        semaphore.release()
    }

    fun snapshot(): Snapshot = Snapshot(
        permits = permits,
        availablePermits = semaphore.availablePermits(),
        inFlight = inFlight.get(),
        entered = entered.get(),
        processed = processed.get(),
        dropped = dropped.get()
    )
}
