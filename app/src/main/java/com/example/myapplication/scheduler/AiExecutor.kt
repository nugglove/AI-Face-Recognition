package com.example.myapplication.scheduler

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * AI 推理工作线程池。
 *
 * - 线程名 ai-infer-1、ai-infer-2 ...，便于在 Profiler/Perfetto 中识别
 * - 有界队列，避免任务无限堆积
 * - 支持运行时调整线程数（1 / 2 / 4 对照实验），下一次提交生效
 * - call{} 是同步封装：把任务交给 ai-infer 线程执行并等待结果，
 *   不改变原有“分析线程同步等待推理”的时序，只把推理线程角色分离出来。
 */
class AiExecutor(initialThreads: Int, queueCapacity: Int) {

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
    private val queueCapacity = queueCapacity.coerceAtLeast(1)
    private val initial = initialThreads.coerceIn(1, 8)

    private val executor = ThreadPoolExecutor(
        initial,
        initial,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(queueCapacity),
        namedThreadFactory("ai-infer-"),
        java.util.concurrent.RejectedExecutionHandler { _, _ ->
            rejected.incrementAndGet()
            throw RejectedExecutionException("ai-infer 队列已满")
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

    fun snapshot(): Snapshot = Snapshot(
        configuredThreads = executor.corePoolSize,
        poolSize = executor.poolSize,
        activeCount = executor.activeCount,
        queueSize = executor.queue.size,
        queueCapacity = queueCapacity,
        completedTasks = executor.completedTaskCount,
        rejectedTasks = rejected.get(),
        threadStates = Thread.getAllStackTraces().keys
            .filter { it.name.startsWith("ai-infer-") }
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
