package com.example.myapplication.perf

import android.content.Context
import com.example.myapplication.scheduler.AiExecutor
import com.example.myapplication.sync.FrameGate
import java.io.File

/**
 * OS 机制相关对象的全局入口，供 CameraPreview（埋点/调度）和调试面板共享同一份状态。
 *
 * 第二阶段（异步生产者-消费者）：
 * - 有界模式（默认）：主进程用 FrameGate(Semaphore) 限制在途帧数，超出直接丢帧；
 *   工作线程池使用有界队列（容量 8，足以容纳最大许可数 4 的任务量）。
 * - 无界对照模式：不使用 FrameGate，改用无界队列的工作线程池，用于观察排队延迟与内存增长。
 *   该模式只适合短时间对照实验，注意队列增长带来的内存压力。
 */
object OsRuntime {

    const val DEFAULT_INFERENCE_THREADS = 1
    const val DEFAULT_GATE_PERMITS = 1
    const val BOUNDED_QUEUE_CAPACITY = 8
    const val UNBOUNDED_QUEUE_CAPACITY = 0

    val metrics = MetricsStore()

    /** 有界模式使用的线程池：有界队列容量 8，线程名 ai-infer-N。 */
    private val boundedExecutor =
        AiExecutor(DEFAULT_INFERENCE_THREADS, BOUNDED_QUEUE_CAPACITY, "ai-infer-")

    /** 无界对照模式使用的线程池：无界队列，线程名 ai-nolimit-N。 */
    private val noLimitExecutor =
        AiExecutor(DEFAULT_INFERENCE_THREADS, UNBOUNDED_QUEUE_CAPACITY, "ai-nolimit-")

    @Volatile
    var backpressureEnabled: Boolean = true
        private set

    @Volatile
    var frameGate: FrameGate = FrameGate(DEFAULT_GATE_PERMITS)
        private set

    init {
        // 启动主线程 Choreographer 掉帧采样（幂等）
        UiJankMonitor.start()
    }

    fun activeExecutor(): AiExecutor =
        if (backpressureEnabled) boundedExecutor else noLimitExecutor

    data class DebugSnapshot(
        val mainPid: Int,
        val metrics: MetricsStore.Snapshot,
        val gate: FrameGate.Snapshot,
        val executor: AiExecutor.Snapshot,
        val threads: List<String>,
        val backpressureEnabled: Boolean
    )

    fun debugSnapshot(): DebugSnapshot {
        val gateSnapshot = frameGate.snapshot()
        val metricsSnapshot = metrics.snapshot()
        return DebugSnapshot(
            mainPid = android.os.Process.myPid(),
            metrics = metricsSnapshot,
            gate = gateSnapshot,
            executor = activeExecutor().snapshot(),
            threads = appThreads(),
            backpressureEnabled = backpressureEnabled
        )
    }

    fun setInferenceThreads(threads: Int) {
        boundedExecutor.resize(threads)
        noLimitExecutor.resize(threads)
    }

    /**
     * 替换当前 FrameGate（新 Gate 从空状态开始计数）。
     * 已在途的帧仍持有旧 Gate 的引用，会在自己的 finally 中释放旧许可，不会出错。
     */
    fun setGatePermits(permits: Int) {
        if (permits == frameGate.permits) return
        frameGate = FrameGate(permits.coerceIn(1, 8))
    }

    /**
     * 切换背压模式：
     * true  = 有界模式（Semaphore 许可 + 有界队列），默认
     * false = 无界对照模式（不使用 Semaphore，无界队列）
     */
    fun setBackpressureEnabled(enabled: Boolean) {
        backpressureEnabled = enabled
    }

    fun resetMetrics() {
        metrics.reset()
        UiJankMonitor.reset()
        frameGate = FrameGate(frameGate.permits)
        boundedExecutor.resetCounters()
        noLimitExecutor.resetCounters()
    }

    fun exportCsv(context: Context): File = metrics.exportCsv(context)

    private fun appThreads(): List<String> =
        Thread.getAllStackTraces().keys
            .filter {
                it.name == "main" ||
                        it.name.startsWith("cam-analyzer") ||
                        it.name.startsWith("ai-infer-") ||
                        it.name.startsWith("ai-nolimit-")
            }
            .sortedBy { it.name }
            .map { "${it.name}(${it.state})" }
}
