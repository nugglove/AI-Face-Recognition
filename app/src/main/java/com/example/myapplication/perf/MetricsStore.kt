package com.example.myapplication.perf

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 帧级埋点仓库：保存最近若干帧的原始样本，计算实时窗口统计并导出 CSV。
 *
 * - 实时面板使用最近 liveWindow 帧计算 FPS / 均值 / P50 / P95
 * - CSV 导出保留内存中的全部样本（最多 maxSamples 帧），供报告使用
 *
 * 线程安全：所有公开方法都用 @Synchronized 保护。
 */
class MetricsStore(
    private val maxSamples: Int = 20_000,
    private val liveWindow: Int = 120
) {

    data class Snapshot(
        val framesRecorded: Long,
        val effectiveFps: Double,
        val summaries: List<StageSummary>,
        val lastUiDispatchMs: Float?,
        val cpuPercent: Double,
        val jank: UiJankMonitor.Snapshot
    )

    private val samples = ArrayList<FrameSample>()
    private var nextFrameId = 0L
    private var recordedTotal = 0L

    private var lastCpuSampleNs = 0L
    private var lastCpuMs = 0L
    private var cpuPercent = 0.0

    @Synchronized
    fun nextFrameId(): Long {
        nextFrameId += 1
        return nextFrameId
    }

    @Synchronized
    fun recordFrame(sample: FrameSample) {
        samples.add(sample)
        recordedTotal += 1
        while (samples.size > maxSamples) {
            samples.removeAt(0)
        }
    }

    /** 主线程真正刷新 UI 后回填该帧的 UI 回传耗时。 */
    @Synchronized
    fun markUiDispatch(frameId: Long, ms: Float) {
        for (i in samples.indices.reversed()) {
            if (samples[i].frameId == frameId) {
                samples[i].uiDispatchMs = ms
                return
            }
        }
    }

    @Synchronized
    fun snapshot(): Snapshot {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        updateCpu(nowNs)

        val window = if (samples.size > liveWindow) {
            samples.subList(samples.size - liveWindow, samples.size)
        } else {
            samples
        }

        val fps = if (window.size >= 2) {
            // 异步流水线下各帧完成顺序可能乱序，先按 startNs 排序再算采样间隔
            val starts = window.map { it.startNs }.sorted()
            val spanNs = starts.last() - starts.first()
            if (spanNs > 0L) {
                (starts.size - 1) * 1_000_000_000.0 / spanNs
            } else {
                0.0
            }
        } else {
            0.0
        }

        val summaries = listOf(
            summarize("排队等待", window) { it.queueWaitMs },
            summarize("预处理(工作线程)", window) { it.preprocessMs },
            summarize("检测", window) { it.detectMs },
            summarize("活体(含预处理)", window) { it.livenessMs },
            summarize("活体模型", window) { it.livenessModelMs },
            summarize("特征提取", window) { it.featureMs },
            summarize("总耗时(含排队)", window) { it.totalMs },
            summarize("UI 回传", window) { it.uiDispatchMs }
        )

        return Snapshot(
            framesRecorded = recordedTotal,
            effectiveFps = fps,
            summaries = summaries,
            lastUiDispatchMs = samples.lastOrNull { it.uiDispatchMs != null }?.uiDispatchMs,
            cpuPercent = cpuPercent,
            jank = UiJankMonitor.snapshot()
        )
    }

    @Synchronized
    fun reset() {
        samples.clear()
        recordedTotal = 0L
        // 注意：nextFrameId 不能归零。CameraPreview 用 frameId 判断结果是否过期，
        // 归零会让重置后的新帧被误判为旧帧而全部丢弃。
        lastCpuSampleNs = 0L
        lastCpuMs = 0L
        cpuPercent = 0.0
    }

    @Synchronized
    fun exportCsv(context: Context): File {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(baseDir, "os_metrics").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "frame_metrics_$stamp.csv")

        file.bufferedWriter().use { writer ->
            writer.write(
                "frameId,startNs,preprocessMs,detectMs,livenessMs,livenessModelMs," +
                        "featureMs,queueWaitMs,totalMs,uiDispatchMs,analyzedAtNs,threadName," +
                        "threadConfig,gatePermits,mode\n"
            )
            for (s in samples) {
                writer.write(
                    listOf(
                        s.frameId,
                        s.startNs,
                        s.preprocessMs,
                        s.detectMs,
                        s.livenessMs,
                        s.livenessModelMs,
                        s.featureMs,
                        s.queueWaitMs,
                        s.totalMs,
                        s.uiDispatchMs ?: "",
                        s.analyzedAtNs,
                        s.threadName,
                        s.threadConfig,
                        s.gatePermits,
                        s.mode
                    ).joinToString(",")
                )
                writer.newLine()
            }
        }

        return file
    }

    private fun updateCpu(nowNs: Long) {
        val cpuMs = android.os.Process.getElapsedCpuTime()
        if (lastCpuSampleNs != 0L) {
            val wallMs = (nowNs - lastCpuSampleNs) / 1_000_000.0
            if (wallMs > 0.0) {
                cpuPercent = ((cpuMs - lastCpuMs) / wallMs) * 100.0
            }
        }
        lastCpuSampleNs = nowNs
        lastCpuMs = cpuMs
    }

    private fun summarize(
        label: String,
        window: List<FrameSample>,
        selector: (FrameSample) -> Float?
    ): StageSummary {
        val values = window.mapNotNull(selector).sorted()
        if (values.isEmpty()) {
            return StageSummary(label, 0, 0.0, 0.0, 0.0, 0.0)
        }
        return StageSummary(
            label = label,
            count = values.size,
            avgMs = values.average(),
            p50Ms = percentile(values, 0.50),
            p95Ms = percentile(values, 0.95),
            maxMs = values.last().toDouble()
        )
    }

    /** 简单最近秩百分位，样本量小，足够用于教学实验面板（完整分析以 CSV 为准）。 */
    private fun percentile(sorted: List<Float>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx].toDouble()
    }
}
