package com.example.myapplication.perf

import android.content.Context
import com.example.myapplication.scheduler.AiExecutor
import com.example.myapplication.sync.FrameGate
import java.io.File

/**
 * OS 机制相关对象的全局入口，供 CameraPreview（埋点/调度）和调试面板共享同一份状态。
 *
 * 目前是“无行为变化”的第一阶段：
 * - FrameGate 默认 1 个许可，分析线程同步执行，不会真的丢帧
 * - AiExecutor 默认 1 个线程，推理仍被同步等待
 * 后续把任务改成异步提交后，才能观察到 2/4 线程收益与背压丢帧。
 */
object OsRuntime {

    const val DEFAULT_INFERENCE_THREADS = 1
    const val DEFAULT_GATE_PERMITS = 1
    const val EXECUTOR_QUEUE_CAPACITY = 2

    val metrics = MetricsStore()
    val aiExecutor = AiExecutor(DEFAULT_INFERENCE_THREADS, EXECUTOR_QUEUE_CAPACITY)

    @Volatile
    var frameGate: FrameGate = FrameGate(DEFAULT_GATE_PERMITS)
        private set

    init {
        // 启动主线程 Choreographer 掉帧采样（幂等）
        UiJankMonitor.start()
    }

    data class DebugSnapshot(
        val mainPid: Int,
        val metrics: MetricsStore.Snapshot,
        val gate: FrameGate.Snapshot,
        val executor: AiExecutor.Snapshot,
        val threads: List<String>
    )

    fun debugSnapshot(): DebugSnapshot {
        val gateSnapshot = frameGate.snapshot()
        val metricsSnapshot = metrics.snapshot()
        return DebugSnapshot(
            mainPid = android.os.Process.myPid(),
            metrics = metricsSnapshot,
            gate = gateSnapshot,
            executor = aiExecutor.snapshot(),
            threads = appThreads()
        )
    }

    fun setInferenceThreads(threads: Int) {
        aiExecutor.resize(threads)
    }

    /**
     * 替换当前 FrameGate（新 Gate 从空状态开始计数）。
     * 已在途的帧仍持有旧 Gate 的引用，会在自己的 finally 中释放旧许可，不会出错。
     */
    fun setGatePermits(permits: Int) {
        if (permits == frameGate.permits) return
        frameGate = FrameGate(permits.coerceIn(1, 8))
    }

    fun resetMetrics() {
        metrics.reset()
        UiJankMonitor.reset()
        frameGate = FrameGate(frameGate.permits)
    }

    fun exportCsv(context: Context): File = metrics.exportCsv(context)

    private fun appThreads(): List<String> =
        Thread.getAllStackTraces().keys
            .filter {
                it.name == "main" ||
                        it.name.startsWith("cam-analyzer") ||
                        it.name.startsWith("ai-infer-")
            }
            .sortedBy { it.name }
            .map { "${it.name}(${it.state})" }
}
