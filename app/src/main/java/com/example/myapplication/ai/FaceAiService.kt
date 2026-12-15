package com.example.myapplication.ai

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.example.myapplication.EdgeFaceModel
import com.example.myapplication.MiniFASNetModel

/**
 * 独立 AI 推理服务，运行在 ":ai" 进程。
 *
 * 它只做两件事：
 * 1. 持有 MiniFASNetV2（活体）与 EdgeFace（特征）两个 ONNX session；
 * 2. 通过 Binder 接收主进程传来的张量，回传概率/特征。
 *
 * 这样能带来三个可观测的好处：
 * - 主进程崩溃不会带走模型，服务重连即可继续；
 * - 两个进程各自有独立的内存上限，大模型不会挤占 UI 堆；
 * - 服务进程被杀时主进程能立刻感知（DeathRecipient），可降级提示。
 */
class FaceAiService : Service() {

    companion object {
        private const val TAG = "FaceAiService"

        /** 崩溃模拟时留给 Binder 回包的时间。 */
        private const val CRASH_DELAY_MS = 150L
    }

    private val lock = Any()

    @Volatile
    private var livenessModel: MiniFASNetModel? = null

    @Volatile
    private var featureModel: EdgeFaceModel? = null

    @Volatile
    private var loadState: String = "未开始加载"

    @Volatile
    private var loadingStarted: Boolean = false

    @Volatile
    private var totalRequests: Int = 0

    @Volatile
    private var failedRequests: Int = 0

    private val binder = object : IFaceAiService.Stub() {

        override fun servicePid(): Int = Process.myPid()

        override fun describe(): String {
            return "pid=${Process.myPid()}，模型=$loadState，" +
                    "累计请求=$totalRequests，失败=$failedRequests"
        }

        override fun isReady(): Boolean =
            livenessModel != null && featureModel != null

        override fun prepareModels() {
            ensureModelsAsync()
        }

        override fun runLiveness(
            tensor: FloatArray,
            requestId: Long,
            sentAtMs: Long
        ): LivenessReply {

            totalRequests++

            val reply = LivenessReply()
            reply.requestId = requestId

            // 调试：把往返延迟也记下来（客户端发送时刻 -> 服务端开始处理）
            val receiveLatency = SystemClock.elapsedRealtime() - sentAtMs

            reply.servicePid = Process.myPid()
            reply.handledAtMs = SystemClock.elapsedRealtime()

            val model = livenessModel

            if (model == null) {

                reply.error = "推理服务模型尚未就绪（$loadState）"
                failedRequests++

                Log.w(TAG, "活体请求 #$requestId 被拒绝：模型未就绪")

                return reply
            }

            return try {

                val startNs = SystemClock.elapsedRealtimeNanos()

                // Binder 线程池是并发的，ONNX session 不能同时被多线程调用
                val result = synchronized(lock) {
                    model.predict(tensor)
                }

                val endNs = SystemClock.elapsedRealtimeNanos()

                reply.inferenceMs = (endNs - startNs) / 1_000_000f
                reply.isLive = result.isLive
                reply.predictedClass = result.predictedClass
                reply.liveScore = result.liveScore
                reply.attackScore = result.attackScore
                reply.probabilities = result.probabilities

                Log.d(
                    TAG,
                    "活体请求 #$requestId 完成：进入服务进程耗时 ${receiveLatency}ms，" +
                            "推理 ${reply.inferenceMs}ms，真人分数 ${result.liveScore}"
                )

                reply

            } catch (e: Exception) {

                failedRequests++
                reply.error = e.message ?: e.javaClass.simpleName

                Log.e(TAG, "活体请求 #$requestId 失败", e)

                reply
            }
        }

        override fun runFeature(
            tensor: FloatArray,
            requestId: Long,
            sentAtMs: Long
        ): FeatureReply {

            totalRequests++

            val reply = FeatureReply()
            reply.requestId = requestId
            reply.servicePid = Process.myPid()
            reply.handledAtMs = SystemClock.elapsedRealtime()

            val receiveLatency = reply.handledAtMs - sentAtMs

            val model = featureModel

            if (model == null) {

                reply.error = "推理服务模型尚未就绪（$loadState）"
                failedRequests++

                return reply
            }

            return try {

                val startNs = SystemClock.elapsedRealtimeNanos()

                val feature = synchronized(lock) {
                    model.extractFeature(tensor)
                }

                val endNs = SystemClock.elapsedRealtimeNanos()

                reply.inferenceMs = (endNs - startNs) / 1_000_000f
                reply.feature = feature

                Log.d(
                    TAG,
                    "特征请求 #$requestId 完成：进入服务进程耗时 ${receiveLatency}ms，" +
                            "推理 ${reply.inferenceMs}ms，维度 ${feature.size}"
                )

                reply

            } catch (e: Exception) {

                failedRequests++
                reply.error = e.message ?: e.javaClass.simpleName

                Log.e(TAG, "特征请求 #$requestId 失败", e)

                reply
            }
        }

        override fun crashForTest() {

            Log.w(TAG, "收到崩溃模拟请求，${CRASH_DELAY_MS}ms 后终止 pid=${Process.myPid()}")

            // 先让 Binder 事务正常返回，再让进程退出，
            // 这样客户端能观察到"调用成功 -> 随即断连"的完整时序
            Handler(Looper.getMainLooper()).postDelayed(
                {
                    Process.killProcess(Process.myPid())
                },
                CRASH_DELAY_MS
            )
        }
    }

    override fun onCreate() {
        super.onCreate()

        Log.d(TAG, "推理服务进程启动，pid=${Process.myPid()}")

        // 服务一起来就开始加载模型，避免第一次请求时卡顿
        ensureModelsAsync()
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.d(TAG, "主进程已绑定推理服务")
        return binder
    }

    override fun onDestroy() {

        Log.d(TAG, "推理服务销毁，pid=${Process.myPid()}")

        synchronized(lock) {

            livenessModel?.close()
            livenessModel = null

            featureModel?.close()
            featureModel = null
        }

        super.onDestroy()
    }

    private fun ensureModelsAsync() {

        synchronized(lock) {

            if (loadingStarted || (livenessModel != null && featureModel != null)) {
                return
            }

            loadingStarted = true
        }

        Thread({

            try {

                loadState = "正在加载模型…"

                val liveness = MiniFASNetModel(applicationContext)

                loadState = "活体模型就绪"

                val feature = EdgeFaceModel(applicationContext)

                synchronized(lock) {
                    livenessModel = liveness
                    featureModel = feature
                }

                loadState = "模型就绪"

                Log.d(TAG, "推理服务模型全部加载完成，pid=${Process.myPid()}")

            } catch (t: Throwable) {

                loadState = "加载失败：${t.message}"

                Log.e(TAG, "推理服务模型加载失败", t)

                synchronized(lock) {
                    loadingStarted = false
                }
            }

        }, "ai-model-loader").start()
    }
}
