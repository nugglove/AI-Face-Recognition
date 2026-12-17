# AI 人脸识别系统

Android 端离线人脸识别应用，Kotlin + Jetpack Compose + ONNX Runtime，全部本地推理。还演示了主进程与独立 `:ai` 推理进程之间的 Binder 通信、单/双进程切换和系统运行状态面板。

## 主要功能

| 功能 | 说明 |
|---|---|
| 人脸检测 | 前置摄像头实时检测人脸框与五点关键点（SCRFD） |
| 活体检测 | 区分真人 / 伪造（MiniFASNetV2） |
| 身份识别 | 余弦相似度 ≥ 0.5 视为同一个人（EdgeFace 512 维特征） |
| 人脸库 | 注册、更新、删除、查重，JSON 持久化 |
| 模型自动加载 | 进入页面自动加载三个模型 |
| 双进程 / 单进程切换 | 活体与特征提取可走独立推理进程 |
| 运行状态面板 | 进程 PID、IPC 次数与时延、帧耗时、FPS、线程数、信号量、模拟服务崩溃、CSV 导出 |

## 环境要求

| 项目 | 版本 / 要求 |
|---|---|
| Android Studio | 支持 AGP 9.5.3 的版本 |
| JDK | 17 及以上 |
| Gradle | 9.6.0（wrapper 自动下载） |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.2.10 |
| Compose BOM | 2026.02.01 |
| ONNX Runtime | 1.32.0 |
| compileSdk / targetSdk | 37（需安装 SDK Platform 37） |
| minSdk | 24（Android 7.0） |
| 设备 | Android 7.0+，ARM64，带前置摄像头 |

## 编译步骤

1. 用 Android Studio 打开项目，等待 Gradle 同步完成。
2. 连接手机，点 Run 即可编译并安装。
3. 命令行编译：

   ```bash
   ./gradlew :app:assembleDebug
   ```

   产物在 `app/build/outputs/apk/debug/app-debug.apk`。首次编译需联网下载 Gradle 和依赖。

| 说明 | 内容 |
|---|---|
| release 签名 | 未配置，`assembleRelease` 产出未签名包，不能直接安装 |
| APK 大小 | 四架构约 176 MB；Android Studio Run 单 ABI 约 62 MB |
| 单 ABI 构建 | `./gradlew :app:assembleDebug -Pandroid.injected.build.abi=arm64-v8a` |

## 模型来源

模型文件在 `app/src/main/assets/models/`，均离线推理。

| 模型 | 文件 | 用途 | 来源 |
|---|---|---|---|
| SCRFD 500M | `scrfd_500m_bnkps_shape640x640.onnx` | 人脸检测（640×640） | InsightFace |
| EdgeFace-XXS | `edgeface_xxs.onnx` | 512 维人脸特征 | EdgeFace |
| MiniFASNetV2 | `minifasnet_v2.onnx` | 活体检测（80×80，输入为 0~255 原始像素） | MiniVision Silent-Face-Anti-Spoofing |

## 运行方式

| 步骤 | 操作 |
|---|---|
| 1 | 启动 App，等待模型状态显示 `3/3 就绪`（自动加载，数秒） |
| 2 | 点「启动摄像头」，正对镜头 |
| 3 | 活体显示「真人」后，可进行「人脸注册」或「身份识别」 |
| 4 | 向下滚动查看「运行架构」卡（单/双进程切换、模拟服务崩溃、重新连接）和「系统运行状态」面板 |

## 实验留档

实验的原始数据、trace、图表和采集脚本都放在 `docs/experiments/`：

| 内容 | 路径 |
|---|---|
| 线程 1/2/4 与有界许可 1/2/4 vs 无界队列的实测 CSV | `docs/experiments/q_*.csv` |
| 实测汇总与原始快照 | `docs/experiments/summary_quick.md`、`docs/experiments/results_quick.json` |
| 对比统计图 | `docs/experiments/chart_threads.png`、`docs/experiments/chart_queue.png` |
| 内核调度 atrace（sched，约 37 MB） | `docs/experiments/trace_sched.txt` |
| atrace 区间统计 | `docs/experiments/trace_summary.md` |
| 系统运行状态面板导出的 CSV | `docs/experiments/os_metrics/` |
| 实验采集与分析脚本 | `docs/experiments/scripts/` |

详细设计见 `docs/` 下的三篇说明文档。
