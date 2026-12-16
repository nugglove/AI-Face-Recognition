package com.example.myapplication.scheduler

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * AI 推理工作线程池。
 *
 * - 线程名由 threadPrefix 决定（默认 ai-infer-1、ai-infer-2 ...），便于在 Profiler/Perfetto 中识别
 * - queueCapacity > 0 为有界队列；queueCapacity == 0 为无界队列（仅用于“无信号量限流”对照实验）
 * - 支持运行时调整线程数（1 / 2 / 4 对照实验），下一次提交生效
 * - call{} 仍保留给需要同步等待的调用方（第二阶段 CameraPreview 不再使用）
 */
class AiExecutor(
    initialThreads: Int,
    queueCapacity: Int,
    private val threadPrefix: String = "ai-infer-"
) {

    data class Snapshot(
        val configuredThreads: Int,
        val poolSize: Int,
        val activeCount: Int,
        val queueSize: Int,
        val queueCapacity: Int,
        val completedTasks: Long,
        val rejectedTasks: Long,
        val threadStates: List<String>
    )

    private val rejected = AtomicLong(0L)
    @Volatile
    private var completedBaseline = 0L
    @Volatile
    private var rejectedBaseline = 0L
    /** 0 表示无界队列（对照模式）；>0 表示有界队列容量。 */
    private val capacity = if (queueCapacity <= 0) 0 else queueCapacity
    private val initial = initialThreads.coerceIn(1, 8)

    private val queue: BlockingQueue<Runnable> =
        if (capacity == 0) LinkedBlockingQueue<Runnable>() else ArrayBlockingQueue<Runnable>(capacity)

    private val executor = ThreadPoolExecutor(
        initial,
        initial,
        0L,
        TimeUnit.MILLISECONDS,
        queue,
        namedThreadFactory(threadPrefix),
        java.util.concurrent.RejectedExecutionHandler { _, _ ->
            rejected.incrementAndGet()
            throw RejectedExecutionException("$threadPrefix 队列已满")
        }
    )

    fun <T> submit(task: () -> T): Future<T> {
        return executor.submit(Callable { task() })
    }

    /**
     * 在当前线程同步等待推理任务完成。异常从 ExecutionException 中拆包抛出，
     * 保持调用方原有的异常处理语义。
     */
    fun <T> call(task: () -> T): T {
        try {
            return submit(task).get()
        } catch (e: ExecutionException) {
            val cause = e.cause
            when (cause) {
                is RuntimeException -> throw cause
                is Error -> throw cause
                else -> throw RuntimeException(cause)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw RuntimeException("ai-infer 调用被中断", e)
        }
    }

    /** 运行时调整工作线程数。增大时先改 maximum 再改 core，减小时反过来。 */
    @Synchronized
    fun resize(threads: Int) {
        val target = threads.coerceIn(1, 8)
        if (target > executor.maximumPoolSize) {
            executor.maximumPoolSize = target
            executor.corePoolSize = target
        } else {
            executor.corePoolSize = target
            executor.maximumPoolSize = target
        }
    }

    fun configuredThreads(): Int = executor.corePoolSize

    /** “重置统计”时调用：把累计计数归零（保留线程池和正在运行的任务）。 */
    fun resetCounters() {
        completedBaseline = executor.completedTaskCount
        rejectedBaseline = rejected.get()
    }

    fun snapshot(): Snapshot = Snapshot(
        configuredThreads = executor.corePoolSize,
        poolSize = executor.poolSize,
        activeCount = executor.activeCount,
        queueSize = executor.queue.size,
        queueCapacity = capacity,
        completedTasks = (executor.completedTaskCount - completedBaseline).coerceAtLeast(0L),
        rejectedTasks = (rejected.get() - rejectedBaseline).coerceAtLeast(0L),
        threadStates = Thread.getAllStackTraces().keys
            .filter { it.name.startsWith(threadPrefix) }
            .sortedBy { it.name }
            .map { "${it.name}(${it.state})" }
    )

    companion object {
        fun namedThreadFactory(prefix: String): ThreadFactory {
            val seq = AtomicInteger(0)
            return ThreadFactory { runnable ->
                Thread(runnable, prefix + seq.incrementAndGet()).apply {
                    isDaemon = false
                    priority = Thread.NORM_PRIORITY
                }
            }
        }
    }
}
