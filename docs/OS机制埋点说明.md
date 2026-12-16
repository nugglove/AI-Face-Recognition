# 操作系统机制：第一阶段埋点与调度骨架

> 对应要求：二（二）2 线程/调度、3 Semaphore/生产者-消费者、4 I/O 事件链、5 调试界面。
> 本阶段目标：**不改原有三模型业务逻辑**，先把线程角色、信号量、埋点、统计和调试面板搭起来。

## 1. 新增文件

| 文件 | 职责 |
|---|---|
| `perf/FrameMetrics.kt` | `FrameSample` 单帧埋点数据、`StageSummary` 统计、`traceSection` 异常安全的 atrace 包装 |
| `perf/MetricsStore.kt` | 线程安全环形存储、最近 120 帧 FPS/均值/P50/P95、主进程 CPU%、CSV 导出 |
| `perf/UiJankMonitor.kt` | Choreographer 掉帧粗测（间隔 > 33ms 记一帧卡顿） |
| `perf/OsRuntime.kt` | 全局单例入口：`metrics`、`aiExecutor`、`frameGate`，线程数/许可数切换、重置、导出 |
| `scheduler/AiExecutor.kt` | 命名的 `ai-infer-N` 线程池（有界队列）、动态调整线程数、执行统计 |
| `sync/FrameGate.kt` | 基于 `Semaphore` 的帧准入控制、在途/进入/完成/丢弃计数 |
| `debug/OsDebugPanel.kt` | Compose 调试面板：进程、线程池、信号量、阶段耗时、FPS、CPU、卡顿、CSV 导出 |

## 2. 对已有文件的改动

### `CameraPreview.kt`

- 分析线程改名为 `cam-analyzer-1`（通过 `AiExecutor.namedThreadFactory`）
- 分析回调开始前 `frameGate.tryEnter()`，失败直接关闭 `ImageProxy` 并返回；`finally` 中先关 `ImageProxy` 再 `gate.exit()`
- 检测、活体、特征三个模型调用改为 `OsRuntime.aiExecutor.call { ... }`，跑在 `ai-infer-N` 线程；**仍由分析线程同步等待结果**，行为与原来一致，只是线程角色被分离、可命名、可调线程数
- 阶段打点：`preprocessTime`、`detectionTime`、`livenessTotalMs`、`rawAi.inferenceMs`（模型纯耗时）、`featureTotalMs`、`totalTime`
- 每帧结束后写入 `MetricsStore`；`mainExecutor` 真正刷新 `overlayState` 后回填 `uiDispatchMs`
- 用 `traceSection(...)` 包住 `cam.preprocess`、`ai.detect`、`cam.livenessPre`、`ai.liveness`、`ai.feature`，并在 `ai-infer` 工作线程内部再加 `ai-detect-work`、`ai-liveness-work`、`ai-feature-work`，供 Perfetto/Profiler 分别观察“分析线程等待”和“推理线程执行”

### `MainActivity.kt`

- 新增 `import com.example.myapplication.debug.OsDebugPanel`
- 在现有“运行架构 / IPC 调试面板”卡片下方插入 `<OsDebugPanel(ipcSnapshot = aiSnapshot, ...)>`

## 3. 调试面板字段与含义

- 主进程 PID / 推理进程 PID / 服务连接状态 / IPC 请求数 / IPC 平均时延 / 两进程 PSS（来自已有 `AiServiceClient.Snapshot`）
- 推理线程池：活跃数 / 池线程数 / 队列长度与容量 / 完成任务数 / 拒绝数 / 线程当前状态
- 信号量：可用许可 / 许可总数、在途 / 已完成 / 丢弃 / 进入任务数、丢帧率
- 性能：有效分析 FPS（最近 120 帧）、主进程 CPU%（`Process.getElapsedCpuTime()`，单核基准，可能 >100%）、UI 卡顿（相邻 vsync >33ms 的帧占比）、最近 UI 回传耗时
- 最近 120 帧阶段耗时：均值、P50、P95、最大（百分位为简单最近秩，完整分析以 CSV 为准）
- 按钮：线程数 1/2/4、Semaphore 许可 1/2、重置统计、导出 CSV

## 4. CSV 导出

- 点击“导出 CSV”写入：
  `Android/data/com.example.myapplication/files/os_metrics/frame_metrics_yyyyMMdd_HHmmss.csv`
- 取回：
  `adb pull /sdcard/Android/data/com.example.myapplication/files/os_metrics/ .`
- 列：`frameId,startNs,preprocessMs,detectMs,livenessMs,livenessModelMs,featureMs,totalMs,uiDispatchMs,analyzedAtNs,threadName,threadConfig,gatePermits,mode`

## 5. 第一阶段已知限制（写进报告）

1. 分析线程同步等待推理结果：同一时刻最多 1 个在途帧，所以 `FrameGate` 默认许可 1 时不会真的丢帧，`dropped` 通常为 0
2. 线程数 1/2/4 在同步流水下不会带来吞吐变化，只有“多一个空闲线程”的差异；真正收益要在把活体/特征任务改成异步提交后观察
3. 主进程 CPU 为单核基准值，不包含 `:ai` 服务进程 CPU；服务进程 CPU 需看 Profiler/Perfetto 或后续通过 AIDL 自报
4. SCRFD 仍在主进程（队友设计，理由是大张量超过 Binder 1MB 限制），所以 `:ai` 里只有活体与特征两个模型

## 6. 下一阶段（异步化）建议

1. 分析线程只保留 `ImageProxy` 拷贝/预处理 + 投递任务；把检测后处理、活体、特征整段搬进 `ai-infer` 工作线程
2. `FrameGate` 的 `tryEnter()` 放在投递前，`gate.exit()` 放在工作任务 `finally`；队列满/提交失败也要释放
3. 处理多线程下共享状态：`livenessStabilizer`、`latestLiveness`、`lastFeatureAttemptTime` 需要帧序控制或锁；`ImageProxy` 必须提前拷贝（`toRotatedBitmap`）
4. 再跑线程数 1/2/4 与许可 1/2 的对照实验，观察 P95、丢帧率、有效 FPS 与内存
