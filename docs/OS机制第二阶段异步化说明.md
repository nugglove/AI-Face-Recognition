# 操作系统机制：第二阶段异步生产者-消费者改造

> 对应要求：二（二）2 线程/调度、3 Semaphore/生产者-消费者。
> 本阶段把第一阶段“分析线程同步等待推理”的流水线改成异步生产者-消费者。

## 1. 改造后的数据流

```
生产者 cam-analyzer 线程（CameraX ImageAnalysis）
  1. 有界模式：frameGate.tryEnter()，拿不到许可 → 关闭 ImageProxy、丢帧计数
  2. 把 ImageProxy 转成旋转后的 Bitmap（toRotatedBitmap）并立即 close()
  3. aiExecutor.submit 任务（不等待结果，分析线程马上返回）

消费者 ai-infer-N 线程池
  1. Bitmap → SCRFD 输入张量（ImagePreprocessor.preprocess(Bitmap)）
  2. SCRFD 检测
  3. synchronized(stateLock) 内串行更新活体/特征状态机（按 frameId 丢弃过期帧）
  4. 结果 post 到主线程更新 overlay / 回调
  5. finally：recycle Bitmap + gate.exit() 释放许可
```

## 2. 改动清单

| 文件 | 改动 |
|---|---|
| `CameraPreview.kt` | 分析回调只做拷贝和投递；新增 `processFrame` 工作线程函数；共享状态用 `stateLock` 保护；`lastStateFrameId` + `latestUiFrameId` 保证旧帧不覆盖新状态/UI；`finally` 释放许可和 Bitmap |
| `ImagePreprocessor.kt` | 新增 `preprocess(Bitmap)` 重载，从已旋转 Bitmap 生成 SCRFD 输入（归一化与 YUV 版本一致） |
| `AiExecutor.kt` | 支持 `queueCapacity == 0` 的无界队列；支持自定义线程名前缀；保留同步 `call{}` |
| `OsRuntime.kt` | 新增有界/无界两个执行器：有界 `ai-infer-`（队列 8）+ FrameGate；无界对照 `ai-nolimit-`（无界队列、不经过 FrameGate）；`backpressureEnabled` 开关 |
| `FrameGate.kt` | 新增 `abort()`：已拿到许可但提交失败/转换失败时释放许可并计入丢帧 |
| `MetricsStore.kt` | FPS 计算支持乱序完成（按 startNs 排序）；重置统计时保留自增 frameId；阶段名称/“总耗时(含排队)”更准确 |
| `ScrfdModel.kt` | 去掉 `detect` 的 `@Synchronized`，允许工作线程并发调用同一 OrtSession（ONNX Runtime Session.Run 线程安全） |
| `OsDebugPanel.kt` | 增加背压模式显示与切换按钮；许可数按钮改为 1/2/4；队列容量 0 显示为 ∞；更新说明文字 |

## 3. 调试面板新增

- **背压模式**：有界并发（Semaphore）/ 无界队列（对照）
- **推理线程数**：1 / 2 / 4（两个执行器同时调整）
- **Semaphore 许可数**：1 / 2 / 4
- 线程池：活跃/池/队列(容量)/完成/拒绝；无界模式队列显示 `n/∞`
- `线程` 列表：`main`、`cam-analyzer-1`、`ai-infer-N`、`ai-nolimit-N`
- 阶段耗时新增/调整：
  - 排队等待：任务提交到工作线程开始处理的等待时间
  - 预处理(工作线程)：工作线程内 `Bitmap → 640×640 张量`
  - 检测：SCRFD 检测耗时
  - 活体(含预处理)、活体模型
  - 特征提取
  - 总耗时(含排队)：从生产者进入回调到工作线程处理完（包含拷贝、排队、检测、活体、特征）
  - UI 回传：从回调进入到主线程真正更新 overlay
- CSV 新增 `queueWaitMs` 列（位于 `featureMs` 与 `totalMs` 之间）

## 4. 行为与预期

- 默认：有界模式、1 个推理线程、Semaphore 许可 1。生产者每帧尝试拿许可，工作线程忙时新帧会被丢弃（`dropped`/丢帧率增长），这是有界背压的预期行为。
- 线程数实验：把许可调到 4，再切换线程数 1/2/4，比较有效 FPS、P50/P95、CPU、UI 卡顿。
- 背压实验：有界模式（许可 1/2/4 + 队列 8）对比无界队列模式（不使用 Semaphore）；无界队列会持续堆积，**只建议短时间（如 5–10 秒）观察**，看到队列/内存增长即可停止，避免 OOM。
- 总耗时变大不一定是 bug：异步后 `totalMs` 包含排队等待时间，这是“吞吐率提高不代表响应更快”的直接数据。

## 5. 已知限制与注意事项

1. **ScrfdModel 并发**：去掉 `@Synchronized` 的前提是 ONNX Runtime `OrtSession.Run` 可被多线程并发调用。如果真机出现 native 崩溃或结果异常，把 `@Synchronized` 加回即可退回串行（但 2/4 线程收益会消失，报告里要如实说明）。
2. **双进程模式**：`:ai` 服务内活体/特征仍由 `FaceAiService` 的 `synchronized(lock)` 串行，因此双进程下线程数提升主要体现在主进程 SCRFD 检测并发；单进程模式下活体/特征可并发（同一 OrtSession 线程安全同上）。
3. **生产者开销**：`toRotatedBitmap` 仍在分析线程执行（约每帧一次 YUV→RGB），因此“有效 FPS”上界仍受它限制；后续可考虑把转换也移入工作线程（需拷贝原始 YUV）。
4. **无界队列内存**：每帧任务持有 Bitmap（约 1 MB 级）和检测输入（640×640×3 Float ≈ 4.9 MB，检测时临时分配），无界队列长时间运行会有 OOM 风险；测试时注意内存并控制时长。
5. **上一阶段面板全为 0 的问题**：本阶段仍需先确认 App 内摄像头是“运行中”且预览有画面；若仍是全 0，请抓 `adb logcat -d -s SCRFD:D` 看是否有“摄像头绑定成功/失败”和回调异常。
6. **未编译验证**：本机没有 Android SDK，需要在队友的 Android Studio 里 Clean + Rebuild 验证。

## 6. 测试步骤

1. 干净构建并安装到 vivo V2307A（确认 `CameraPreview.kt` 含 `processFrame`、`OsRuntime.activeExecutor()`）。
2. 启动摄像头，保持画面有人脸，确认检测框/活体/注册/识别正常。
3. 看调试面板：“系统运行状态”中线程列表应有 `cam-analyzer-1`、`ai-infer-N`，信号量进入/完成/丢弃随帧变化。
4. 线程实验：许可 4 → 线程 1/2/4 各运行 30 秒，每次点“重置统计”，导出 CSV。
5. 背压实验：有界（许可 1/2）+ 无界队列各运行短时间，对比队列长度、丢帧率、总耗时 P95、UI 回传、内存。
6. 单/双进程对照沿用已有 IPC 面板，记录 IPC 时延、端到端延迟（CSV `totalMs`）和两进程 PSS。
7. 用 Profiler/Perfetto 抓 `cam-analyzer-1`、`ai-infer-N` 的等待/运行时间线。
