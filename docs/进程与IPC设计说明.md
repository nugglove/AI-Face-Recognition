# 双进程 AI 推理架构说明

> 实测设备：vivo V2307A（Android 15 / API 35，arm64-v8a）
> 应用：`com.example.myapplication`，debug 包，进程名 `com.example.myapplication` 与 `com.example.myapplication:ai`

## 1. 拆分依据

摄像头采集、UI、数据库留在主进程；**活体检测（MiniFASNetV2）与特征提取（EdgeFace）** 放进独立进程 `:ai`。

人脸检测（SCRFD）留在主进程，原因是数据量：

| 模型 | 单次输入 | 大小 | 走 Binder？ |
|---|---|---|---|
| SCRFD 检测 | 3×640×640 float | 4.9 MB | 否，超过 Binder 单次事务上限（1 MB），需要 ashmem/AHardwareBuffer |
| MiniFASNetV2 活体 | 3×80×80 float | 76.8 KB | 是 |
| EdgeFace 特征 | 3×112×112 float | 150.5 KB | 是 |

结论：只把「小输入、小输出」的推理搬进服务进程，是这套方案能在不上共享内存的前提下成立的关键。

## 2. 进程角色与调用链

```
主进程 com.example.myapplication
  ├── CameraX 采集 → ImagePreprocessor → ScrfdModel.detect（进程内）
  ├── LivenessPreprocessor → AiInference.runLiveness(tensor) ─┐
  ├── FaceAligner → EdgeFacePreprocessor → AiInference.runFeature(tensor) ─┤
  ├── FaceDatabase / Compose UI / 调试面板                    │
  └── AiServiceClient（统计、超时、死亡回调、重连）            │
                                                              │ Binder
  :ai 进程 com.example.myapplication:ai                       │
  ├── FaceAiService（onBind 返回 IFaceAiService.Stub）        │
  ├── MiniFASNetModel（80×80 → 3 类）                          │
  └── EdgeFaceModel（112×112 → 512 维）  ←───────────────────┘
```

`AiInference` 是抽象层，两个实现共用同一套摄像头代码：

- `LocalAiInference`：直接调用进程内模型（单进程基线）
- `RemoteAiInference`：走 Binder（双进程）

界面上的开关只切换 `aiInference` 的指向，其余逻辑不感知。

## 3. IPC 协议

`app/src/main/aidl/com/example/myapplication/ai/IFaceAiService.aidl`

```aidl
interface IFaceAiService {
    int servicePid();
    String describe();
    boolean isReady();
    void prepareModels();
    LivenessReply runLiveness(in float[] tensor, long requestId, long sentAtMs);
    FeatureReply  runFeature(in float[] tensor, long requestId, long sentAtMs);
    void crashForTest();
}
```

两个返回值都是手写 `Parcelable`（`LivenessReply.kt` / `FeatureReply.kt`），字段覆盖题目要求的「请求编号、发送/接收时间、进程 PID、异常状态」：

| 字段 | 含义 |
|---|---|
| `requestId` | 主进程递增分配，用于和发起端记录对齐 |
| `sentAtMs` | 请求发出时的 `elapsedRealtime()` |
| `handledAtMs` | 服务端开始推理的时间 |
| `servicePid` | 服务进程 PID（客户端用它核对是否换了进程） |
| `inferenceMs` | 服务端内部纯推理耗时 |
| `error` | 非空表示本次失败（模型未就绪、张量尺寸不符、推理异常） |

客户端另记录 `costMs = 收到回复时刻 - 发出时刻`，这个值包含序列化、跨进程调度、推理，是真正的端到端 IPC 时延。

## 4. 关键实现点

| 文件 | 职责 |
|---|---|
| `ai/FaceAiService.kt` | `:ai` 进程服务；`onCreate` 里后台线程加载两个模型；Binder 方法用 `synchronized` 包住推理（Binder 线程池是并发的，ORT session 不能并发调用） |
| `ai/AiServiceClient.kt` | 绑定/解绑、`linkToDeath` 死亡回调、超时（活体 1500 ms / 特征 2000 ms）、指数退避重连（300→600→1200→2400 ms，上限 4000 ms）、环形统计（最近 12 条）、两进程 PSS 采样 |
| `ai/AiInference.kt` | 本地/远程两种后端 + `AiLivenessOutput` |
| `MainActivity.kt` | 运行架构面板、单/双进程开关、500 ms 轮询快照 |
| `CameraPreview.kt` | 通过 `AiInference` 取结果，与进程模型无关 |

异常处理链路：

```
调用超时        → 记「超时」→ handleLost → 连接状态变「已断开」→ 指数退避重连
远端抛异常      → 记「异常」→ 同上
reply.error 非空 → 记「失败」，连接保持
服务进程被杀    → Binder DeathRecipient 触发 → 记「Binder 死亡（推理进程已退出）」
                  → 状态「连接中（已重连 N 次）」→ 重新 bind → 新 PID → 自动 prepareModels
```

## 5. 实测数据（同一台设备）

### 5.1 IPC 时延

| 指标 | 数值 |
|---|---|
| 活体请求端到端 | 6–11 ms（平均 7.4–8.8 ms） |
| 特征请求端到端 | 12–14 ms |
| 服务端纯推理（活体） | 4.7–6.0 ms |
| 平均额外开销 | **约 3–5 ms / 次**（序列化 + 进程切换 + 唤醒） |

活体推理按 200 ms 一次触发，即 5 次/秒，5 ms 的开销占单帧预算 2.5%，不影响 25 fps 的检测循环。

### 5.2 内存（`dumpsys meminfo` 的 TOTAL PSS）

| 配置 | 主进程 | `:ai` 进程 | 合计 |
|---|---|---|---|
| 单进程 | 188 MB | 0（服务未启用） | 188 MB |
| 双进程 | 169 MB | 104 MB | **273 MB** |

双进程比单进程多约 **85 MB**，正好是两个 ORT session 加模型的常驻开销。切回双进程时会显式 `close()` 主进程里多余的模型，主进程 PSS 从 188 MB 回落到 141 MB。

### 5.3 故障注入

点「模拟服务崩溃」→ 服务进程 `Process.killProcess(Process.myPid())`：

| 阶段 | 界面表现 |
|---|---|
| 崩溃瞬间 | 最近异常：`Binder 死亡（推理进程已退出）`；服务连接 `连接中（已重连 1 次）`；模型状态 `1/3 就绪`，两行变「等待推理服务进程…」；进程内存里推理进程变 `—` |
| 约 2 s 后 | 连接恢复，推理进程 PID 由 `21044` 变为 `22056`，模型状态回到 `3/3 就绪`，IPC 请求继续累加 |
| 主进程 | 全程存活，摄像头预览与 UI 无中断 |

## 6. 权衡分析

### IPC 开销

- 小张量（76–150 KB）每帧多 3–5 ms，可以接受。
- 大张量不适用：SCRFD 输入 4.9 MB，要么分片要么 ashmem，前者等于把一帧拆成 5 次事务、后者增加生命周期管理成本，收益不抵复杂度。
- 频率是隐藏成本：如果活体也提到 30 fps，IPC 次数会到 30 次/秒，5 ms × 30 = 150 ms/s，仍在预算内，但 CPU 唤醒次数明显上升。

### 内存占用

- 双进程多约 85 MB，主要来自两套 ONNX Runtime 与模型会话。
- 收益是主进程峰值不随模型膨胀而上升：换更大的模型只会推高 `:ai` 的占用，UI 进程仍然稳定在 169 MB。
- 低端机上 273 MB 有被 LMK 杀掉 `:ai` 的风险，所以重连逻辑必须存在，而不是可选项。

### 故障隔离

- 单进程：推理 OOM 或 native 崩溃直接带走整个 App，摄像头预览、已采集特征、注册状态全丢。
- 双进程：只有 `:ai` 死亡，主进程靠 Binder DeathRecipient 感知，提示语、超时、重连都能恢复，摄像头会话不中断。
- 代价是「半死」状态：`:ai` 还活着但模型加载失败时，界面需要区分「连上了但没就绪」，因此 `isReady()` 与连接状态是两个独立维度。

### 系统复杂度

- 需要 AIDL + Parcelable、死亡回调、超时判定、重连退避、跨进程数据校验，代码量比单进程多约 600 行。
- 调试成本上升：日志分两个进程、断点要分别附加、崩溃栈不在同一个 pid 里。
- 单/双进程开关本身也增加了一条分支：模型在哪加载、切模式时谁释放谁，都是容易漏的地方（本次就踩过一次：切回双进程时主进程没释放旧模型，内存翻倍）。

## 7. 已知限制

1. SCRFD 没有跨进程，因此「推理完全隔离」只成立一部分；要彻底隔离需要引入共享内存。
2. 崩溃恢复依赖 Android 自动重启服务，若在极短时间内连续崩溃，会退化为反复重连，面板上的「已重连 N 次」会持续增长。
3. IPC 统计只保留最近 12 条记录与均值/峰值，没有持久化。
4. `simulateCrash` 走的是 `killProcess`，属于正常异常路径，不涉及 SELinux 权限问题；真实 native 崩溃的 tombstone 收集未覆盖。
