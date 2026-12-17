# atrace 线程时间线（p16 用）

抓取命令（vivo V2307A，无需 root）：

    adb shell atrace -t 4 -a com.example.myapplication > trace_app.txt

解析 app 进程 9881 的 tracing_mark_write B/E 区间，4 秒内共 325 个区间：

| 区间 | 线程 | 次数 | 平均 ms | P50 ms | 最大 ms |
|---|---|---|---|---|---|
| cam.toBitmap | cam-analyzer-1 | 50 | 24.14 | 24.03 | 31.81 |
| cam.preprocess.bitmap | ai-infer-1 | 49 | 7.84 | 7.80 | 10.17 |
| ai.detect | ai-infer-1 | 49 | 26.65 | 25.91 | 44.14 |
| cam.livenessPre | ai-infer-1 | 17 | 2.51 | 2.01 | 7.36 |
| ai.liveness | ai-infer-1 | 17 | 10.60 | 10.02 | 16.92 |
| ai.feature | ai-infer-1 | 4 | 11.27 | 11.24 | 12.78 |

- 采集线程只做 cam.toBitmap（约 24 ms），之后把任务交给线程池；
- 推理线程 ai-infer-1 顺序做预处理（约 8 ms）+ SCRFD 检测（约 27 ms）；
- 活体（预处理 + MiniFASNet，约 13 ms）和特征（EdgeFace，约 11 ms）只在检测到人脸后才追加；
- 图 p16 `ppt_assets/trace_timeline.png` 取 0.8 秒窗口（约 8 帧）。
