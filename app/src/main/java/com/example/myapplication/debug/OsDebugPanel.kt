package com.example.myapplication.debug

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.ai.AiServiceClient
import com.example.myapplication.perf.OsRuntime
import com.example.myapplication.perf.StageSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * “系统运行状态 / OS 机制”调试面板。
 *
 * 展示进程、线程池、Semaphore 许可、帧统计、阶段耗时 P50/P95、FPS、CPU、UI 卡顿，
 * 并提供线程数、许可数切换与 CSV 导出。
 */
@Composable
fun OsDebugPanel(
    ipcSnapshot: AiServiceClient.Snapshot? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf(OsRuntime.debugSnapshot()) }
    var exportPath by remember { mutableStateOf<String?>(null) }

    val modeSummary = if (snapshot.backpressureEnabled) {
        "许可 ${snapshot.gate.permits}"
    } else {
        "无界对照"
    }
    val queueCapacityText =
        if (snapshot.executor.queueCapacity == 0) "∞" else snapshot.executor.queueCapacity.toString()

    LaunchedEffect(Unit) {
        while (isActive) {
            snapshot = OsRuntime.debugSnapshot()
            delay(500L)
        }
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "系统运行状态",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${snapshot.executor.configuredThreads} 线程 / $modeSummary",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            OsInfoRow(
                "背压模式",
                if (snapshot.backpressureEnabled) {
                    "有界并发（Semaphore）"
                } else {
                    "无界队列（对照）"
                }
            )

            OsInfoRow("主进程 PID", snapshot.mainPid.toString())
            OsInfoRow(
                "推理进程",
                ipcSnapshot?.let {
                    val pid = if (it.servicePid > 0) it.servicePid.toString() else "—"
                    "PID $pid · ${it.state.label}"
                } ?: "—"
            )
            OsInfoRow(
                "IPC 请求",
                ipcSnapshot?.let {
                    "${it.totalCalls} 次（成功 ${it.okCalls} / 失败 ${it.failedCalls} / 超时 ${it.timeoutCalls}）"
                } ?: "—"
            )
            OsInfoRow(
                "IPC 平均时延",
                ipcSnapshot?.let {
                    if (it.okCalls > 0) {
                        "%.1f ms（峰值 %d ms）".format(it.avgCostMs, it.maxCostMs)
                    } else {
                        "—"
                    }
                } ?: "—"
            )
            OsInfoRow(
                "进程内存",
                ipcSnapshot?.let {
                    val serviceMem =
                        if (it.servicePssKb > 0) "${it.servicePssKb / 1024} MB" else "—"
                    "主 ${it.mainPssKb / 1024} MB · 推理 $serviceMem"
                } ?: "—"
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text("线程 / 线程池", style = MaterialTheme.typography.labelMedium)
            OsInfoRow(
                "推理线程池",
                "活跃 ${snapshot.executor.activeCount} / 池 ${snapshot.executor.poolSize} · " +
                        "队列 ${snapshot.executor.queueSize}/$queueCapacityText · " +
                        "完成 ${snapshot.executor.completedTasks} · " +
                        "拒绝 ${snapshot.executor.rejectedTasks}"
            )
            Text(
                text = snapshot.threads.joinToString("  ").ifEmpty { "（无）" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text("信号量 / 帧准入", style = MaterialTheme.typography.labelMedium)
            OsInfoRow(
                "可用许可",
                "${snapshot.gate.availablePermits} / ${snapshot.gate.permits}"
            )
            OsInfoRow(
                "在途 / 完成 / 丢弃",
                "${snapshot.gate.inFlight} / ${snapshot.gate.processed} / ${snapshot.gate.dropped}" +
                        "（丢帧率 %.1f%%）".format(snapshot.gate.dropRatePercent)
            )
            OsInfoRow("进入任务数", snapshot.gate.entered.toString())

            Spacer(modifier = Modifier.height(6.dp))

            Text("性能", style = MaterialTheme.typography.labelMedium)
            OsInfoRow(
                "有效分析 FPS",
                "%.1f".format(snapshot.metrics.effectiveFps)
            )
            OsInfoRow(
                "主进程 CPU",
                "%.0f%%（单核基准）".format(snapshot.metrics.cpuPercent)
            )
            OsInfoRow(
                "UI 卡顿",
                "${snapshot.metrics.jank.jankFrames}/${snapshot.metrics.jank.totalFrames} 帧 >33ms" +
                        "（%.1f%%）".format(snapshot.metrics.jank.ratioPercent)
            )
            OsInfoRow(
                "最近 UI 回传",
                snapshot.metrics.lastUiDispatchMs?.let { "%.1f ms".format(it) } ?: "—"
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                "最近 120 帧阶段耗时（ms）",
                style = MaterialTheme.typography.labelMedium
            )
            snapshot.metrics.summaries.forEach { summary ->
                StageSummaryRow(summary)
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text("推理线程数", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 4).forEach { n ->
                    OutlinedButton(
                        onClick = { OsRuntime.setInferenceThreads(n) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 8.dp)
                    ) {
                        Text(
                            text = if (snapshot.executor.configuredThreads == n) "✓ $n" else "$n",
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Text("Semaphore 许可数", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 4).forEach { n ->
                    OutlinedButton(
                        onClick = { OsRuntime.setGatePermits(n) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 8.dp)
                    ) {
                        Text(
                            text = if (snapshot.gate.permits == n) "✓ $n" else "$n",
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Text("背压 / 排队模式", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { OsRuntime.setBackpressureEnabled(true) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 4.dp, horizontal = 8.dp)
                ) {
                    Text(
                        text = if (snapshot.backpressureEnabled) "✓ 有界并发" else "有界并发",
                        fontSize = 12.sp
                    )
                }
                OutlinedButton(
                    onClick = { OsRuntime.setBackpressureEnabled(false) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 4.dp, horizontal = 8.dp)
                ) {
                    Text(
                        text = if (!snapshot.backpressureEnabled) "✓ 无界队列" else "无界队列",
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { OsRuntime.resetMetrics() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("重置统计", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                OsRuntime.exportCsv(context)
                            }
                            exportPath = file.absolutePath
                            Toast.makeText(
                                context,
                                "已导出：${file.absolutePath}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("导出 CSV", fontSize = 12.sp)
                }
            }

            exportPath?.let { path ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "CSV：$path",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "说明：第二阶段已改为异步生产者-消费者，分析线程只拷贝帧并投递任务，" +
                        "推理与后处理在 ai-infer 线程执行；有界模式用 Semaphore 许可限制在途帧并丢帧，" +
                        "无界队列仅用于短时对照实验，注意内存增长。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun OsInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.38f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.62f)
        )
    }
}

@Composable
private fun StageSummaryRow(summary: StageSummary) {
    if (summary.count > 0) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 1.dp)
        ) {
            Text(
                text = summary.label,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.weight(0.34f)
            )
            Text(
                text = "均值 %.1f · P50 %.1f · P95 %.1f · 最大 %.1f".format(
                    summary.avgMs,
                    summary.p50Ms,
                    summary.p95Ms,
                    summary.maxMs
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(0.66f)
            )
        }
    }
}
