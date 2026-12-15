package com.example.myapplication.ai

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Debug
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.ArrayDeque
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * 主进程侧的推理服务客户端。
 *
 * 负责：
 * - 绑定 / 解绑 :ai 进程、监听 Binder 死亡；
 * - 为每次请求分配 requestId、记录发送时刻、耗时与异常状态；
 * - 超时保护（Future.get(timeout)）与断线自动重连（指数退避）。
 *
 * 所有 Binder 调用都是同步的，调用方应放在工作线程
 * （CameraPreview 的分析线程本来就在单线程池里）。
 */
class AiServiceClient(private val context: Context) {

    companion object {
        private const val TAG = "AiServiceClient"

        const val LIVENESS_TIMEOUT_MS = 1500L
        const val FEATURE_TIMEOUT_MS = 2000L

        private const val MAX_RECORDS = 12
        private const val MAX_COST_SAMPLES = 50
        private const val MAX_REBIND_DELAY_MS = 4000L
    }

    enum class ConnectionState(val label: String) {
        IDLE("未启动"),
        CONNECTING("连接中"),
        CONNECTED("已连接"),
        DISCONNECTED("已断开")
    }

    /** 一次 IPC 调用的流水记录。 */
    data class CallRecord(
        val seq: Long,
        val kind: String,
        val sendMs: Long,
        val costMs: Long,
        val status: String,
        val servicePid: Int
    )

    /** 供调试面板一次性取走的快照。 */
    data class Snapshot(
        val state: ConnectionState,
        val mainPid: Int,
        val servicePid: Int,
        val modelsReady: Boolean,
        val totalCalls: Int,
        val okCalls: Int,
        val failedCalls: Int,
        val timeoutCalls: Int,
        val avgCostMs: Double,
        val maxCostMs: Long,
        val mainPssKb: Int,
        val servicePssKb: Int,
        val lastError: String?,
        val rebindAttempt: Int,
        val records: List<CallRecord>
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private val lock = Any()

    private val callExecutor = Executors.newCachedThreadPool()

    private val requestSeq = AtomicLong(0L)

    private val costSamples = ArrayDeque<Long>()

    private val records = ArrayDeque<CallRecord>()

    @Volatile
    private var shouldBind = false

    @Volatile
    private var bound = false

    @Volatile
    private var service: IFaceAiService? = null

    @Volatile
    private var state = ConnectionState.IDLE

    @Volatile
    private var modelsReady = false

    @Volatile
    private var servicePid = 0

    @Volatile
    private var lastError: String? = null

    private var totalCalls = 0
    private var okCalls = 0
    private var failedCalls = 0
    private var timeoutCalls = 0
    private var maxCostMs = 0L
    private var rebindAttempt = 0

    private val deathRecipient = IBinder.DeathRecipient {
        handleLost("Binder 死亡（推理进程已退出）")
    }

    private val connection = object : ServiceConnection {

        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {

            if (binder == null) {
                handleLost("onServiceConnected 收到空 binder")
                return
            }

            try {
                binder.linkToDeath(deathRecipient, 0)
            } catch (e: Exception) {
                Log.w(TAG, "linkToDeath 失败", e)
            }

            val stub = IFaceAiService.Stub.asInterface(binder)

            synchronized(lock) {
                service = stub
                bound = true
                state = ConnectionState.CONNECTED
                rebindAttempt = 0
                lastError = null
            }

            servicePid = runCatching { stub.servicePid() }.getOrDefault(0)

            // 让服务进程开始加载模型（幂等）
            runCatching { stub.prepareModels() }

            Log.d(TAG, "已连接推理服务，pid=$servicePid")

            // 模型加载需要一点时间，稍后再刷新就绪状态
            mainHandler.postDelayed({ refreshReady() }, 600L)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            handleLost("服务端 onServiceDisconnected")
        }
    }

    // ==============================
    // 绑定与重连
    // ==============================

    fun start() {

        synchronized(lock) {
            if (shouldBind) return
            shouldBind = true
        }

        bind()
    }

    fun stop() {

        synchronized(lock) {
            shouldBind = false
            service = null
            state = ConnectionState.IDLE
            modelsReady = false
            servicePid = 0
        }

        unbindQuietly()
    }

    /** 调试面板的「立即重连」按钮。 */
    fun reconnectNow() {

        synchronized(lock) {
            shouldBind = true
            service = null
            modelsReady = false
        }

        unbindQuietly()

        mainHandler.post { bind() }
    }

    private fun bind() {

        synchronized(lock) {

            if (!shouldBind || service != null || bound) return

            state = ConnectionState.CONNECTING
        }

        val intent = Intent(context, FaceAiService::class.java)

        val ok = try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            Log.e(TAG, "bindService 抛异常", e)
            false
        }

        if (!ok) {
            synchronized(lock) {
                state = ConnectionState.DISCONNECTED
            }
            scheduleRebind("bindService 返回 false")
        }
    }

    private fun unbindQuietly() {

        val wasBound: Boolean

        synchronized(lock) {
            wasBound = bound
            bound = false
        }

        if (!wasBound) return

        try {
            context.unbindService(connection)
        } catch (e: Exception) {
            Log.w(TAG, "unbindService 失败", e)
        }
    }

    private fun handleLost(reason: String) {

        synchronized(lock) {

            if (service == null && state == ConnectionState.DISCONNECTED) {
                // 已经处理过，避免重复重连
                return
            }

            service = null
            state = ConnectionState.DISCONNECTED
            modelsReady = false
            lastError = reason
        }

        Log.w(TAG, "推理服务断开：$reason")

        scheduleRebind(reason)
    }

    private fun scheduleRebind(reason: String) {

        if (!shouldBind) return

        val delay: Long

        synchronized(lock) {
            rebindAttempt++
            delay = (300L shl (rebindAttempt - 1).coerceIn(0, 3))
                .coerceAtMost(MAX_REBIND_DELAY_MS)
        }

        Log.d(TAG, "${delay}ms 后尝试第 $rebindAttempt 次重连（原因：$reason）")

        mainHandler.postDelayed(
            {
                unbindQuietly()
                bind()
            },
            delay
        )
    }

    private fun refreshReady() {

        val svc = service ?: return

        modelsReady = runCatching { svc.isReady() }.getOrDefault(false)
    }

    // ==============================
    // 对外推理接口
    // ==============================

    fun isReady(): Boolean = state == ConnectionState.CONNECTED && modelsReady

    fun runLiveness(tensor: FloatArray): AiLivenessOutput {

        val reply = performCall(
            kind = "活体",
            timeoutMs = LIVENESS_TIMEOUT_MS,
            validate = { r -> r.error }
        ) { svc, id, sentAt ->
            svc.runLiveness(tensor, id, sentAt)
        }

        return AiLivenessOutput(
            isLive = reply.isLive,
            liveScore = reply.liveScore,
            attackScore = reply.attackScore,
            probabilities = reply.probabilities,
            predictedClass = reply.predictedClass,
            inferenceMs = reply.inferenceMs,
            servicePid = reply.servicePid,
            viaIpc = true
        )
    }

    fun runFeature(tensor: FloatArray): FloatArray {

        val reply = performCall(
            kind = "特征",
            timeoutMs = FEATURE_TIMEOUT_MS,
            validate = { r -> r.error }
        ) { svc, id, sentAt ->
            svc.runFeature(tensor, id, sentAt)
        }

        return reply.feature
    }

    /** 调试面板的「模拟服务崩溃」按钮。 */
    fun crashServiceForTest() {

        val svc = service ?: return

        runCatching { svc.crashForTest() }
            .onFailure { Log.w(TAG, "发送崩溃指令失败", it) }
    }

    /**
     * 统一的调用包装：分配 requestId、计时、超时、异常分类与自动重连。
     */
    private fun <T> performCall(
        kind: String,
        timeoutMs: Long,
        validate: (T) -> String?,
        block: (IFaceAiService, Long, Long) -> T
    ): T {

        val id = requestSeq.incrementAndGet()
        val sendMs = SystemClock.elapsedRealtime()

        val svc = service

        if (svc == null || state != ConnectionState.CONNECTED) {

            record(id, kind, sendMs, 0L, "未连接", 0)

            throw IllegalStateException("推理服务未连接，请稍后重试")
        }

        val startNs = SystemClock.elapsedRealtimeNanos()

        val future = callExecutor.submit(Callable {
            block(svc, id, sendMs)
        })

        val result: T

        try {

            result = future.get(timeoutMs, TimeUnit.MILLISECONDS)

        } catch (e: TimeoutException) {

            future.cancel(true)

            val costMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L

            record(id, kind, sendMs, costMs, "超时", servicePid)

            synchronized(lock) { lastError = "请求 #$id $kind 超时（${timeoutMs}ms）" }

            // 超时通常意味着服务卡死，直接重建连接
            handleLost("请求 #$id $kind 超时")

            throw IllegalStateException("推理请求超时（${timeoutMs}ms），已触发重连")

        } catch (e: ExecutionException) {

            val costMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L
            val cause = e.cause ?: e

            record(id, kind, sendMs, costMs, "异常", servicePid)

            synchronized(lock) {
                lastError = "请求 #$id $kind 异常：${cause.message}"
            }

            throw IllegalStateException(
                "推理调用失败：${cause.message ?: cause.javaClass.simpleName}"
            )
        }

        val costMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L

        val businessError = validate(result)

        if (businessError != null) {

            record(id, kind, sendMs, costMs, "失败", servicePid)

            synchronized(lock) { lastError = "请求 #$id $kind：$businessError" }

            throw IllegalStateException(businessError)
        }

        record(id, kind, sendMs, costMs, "成功", servicePid)

        return result
    }

    private fun record(
        id: Long,
        kind: String,
        sendMs: Long,
        costMs: Long,
        status: String,
        pid: Int
    ) {

        synchronized(lock) {

            totalCalls++

            when (status) {
                "成功" -> {
                    okCalls++
                    costSamples.addLast(costMs)
                    while (costSamples.size > MAX_COST_SAMPLES) {
                        costSamples.removeFirst()
                    }
                    if (costMs > maxCostMs) maxCostMs = costMs
                }

                "超时" -> timeoutCalls++

                else -> failedCalls++
            }

            records.addLast(CallRecord(id, kind, sendMs, costMs, status, pid))

            while (records.size > MAX_RECORDS) {
                records.removeFirst()
            }
        }
    }

    // ==============================
    // 调试面板快照
    // ==============================

    fun snapshot(includeMemory: Boolean = false): Snapshot {

        // 顺手刷新一次就绪状态（只读调用，很轻）
        if (state == ConnectionState.CONNECTED) {
            refreshReady()
        }

        val svcPid = servicePid

        var mainKb = 0
        var serviceKb = 0

        if (includeMemory) {

            val pids = if (svcPid > 0) {
                intArrayOf(Process.myPid(), svcPid)
            } else {
                intArrayOf(Process.myPid())
            }

            val pss = readPss(pids)

            mainKb = pss.getOrElse(0) { 0 }

            if (pids.size > 1) {
                serviceKb = pss.getOrElse(1) { 0 }
            }
        }

        synchronized(lock) {

            val avg = if (costSamples.isEmpty()) {
                0.0
            } else {
                costSamples.average()
            }

            return Snapshot(
                state = state,
                mainPid = Process.myPid(),
                servicePid = svcPid,
                modelsReady = modelsReady,
                totalCalls = totalCalls,
                okCalls = okCalls,
                failedCalls = failedCalls,
                timeoutCalls = timeoutCalls,
                avgCostMs = avg,
                maxCostMs = maxCostMs,
                mainPssKb = mainKb,
                servicePssKb = serviceKb,
                lastError = lastError,
                rebindAttempt = rebindAttempt,
                records = records.toList()
            )
        }
    }

    private fun readPss(pids: IntArray): IntArray {

        val out = IntArray(pids.size)

        try {

            val am = context.getSystemService(Context.ACTIVITY_SERVICE)
                    as? ActivityManager ?: return out

            val infos: Array<Debug.MemoryInfo> = am.getProcessMemoryInfo(pids)

            for (i in infos.indices) {
                out[i] = infos[i].totalPss
            }

        } catch (t: Throwable) {
            Log.w(TAG, "读取进程 PSS 失败", t)
        }

        return out
    }
}
