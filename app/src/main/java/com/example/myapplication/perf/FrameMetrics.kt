package com.example.myapplication.perf

import android.os.Trace

/**
 * 单帧的埋点数据（第二阶段异步流水线）。
 *
 * 所有时间均为 SystemClock.elapsedRealtimeNanos() 时间轴，单位字段里明确带 Ms 的除外。
 * 说明：
 * - queueWaitMs 为任务提交到工作线程开始处理的等待时间
 * - preprocessMs 为工作线程内 Bitmap → SCRFD 输入预处理耗时
 * - detectMs 为 SCRFD 检测耗时；livenessMs / featureMs 为对应阶段耗时
 * - livenessModelMs 是模型纯推理耗时（双进程时为服务端返回值，单进程时为本地推理耗时）
 * - totalMs 从摄像头回调进入到工作线程处理完成（包含拷贝、排队、检测、活体、特征）
 * - uiDispatchMs 是 mainExecutor 真正执行 UI 更新时间点相对摄像头回调进入时刻的差值
 */
data class FrameSample(
    val frameId: Long,
    val startNs: Long,
    val preprocessMs: Float,
    val detectMs: Float,
    val livenessMs: Float,
    val livenessModelMs: Float,
    val featureMs: Float,
    val queueWaitMs: Float,
    val totalMs: Float,
    val analyzedAtNs: Long,
    val threadName: String,
    val threadConfig: Int,
    val gatePermits: Int,
    val mode: String,
    var uiDispatchMs: Float? = null
)

/** 一段时间窗口内某阶段的统计结果（ms）。 */
data class StageSummary(
    val label: String,
    val count: Int,
    val avgMs: Double,
    val p50Ms: Double,
    val p95Ms: Double,
    val maxMs: Double
)

/**
 * 给任意代码段包一层 atrace 区间，异常时也能正确 endSection。
 * 供 Perfetto / Android Studio Profiler 抓取线程时间线。
 */
inline fun <T> traceSection(name: String, block: () -> T): T {
    Trace.beginSection(name)
    try {
        return block()
    } finally {
        Trace.endSection()
    }
}
