
package com.example.myapplication

import java.util.ArrayDeque

data class StableLivenessResult(
    val isLive: Boolean?,
    val liveScore: Float,
    val attackScore: Float,
    val frameCount: Int,
    val stable: Boolean
)

class LivenessStabilizer(
    private val windowSize: Int = 5,
    private val minimumFrames: Int = 3
) {

    private val history =
        ArrayDeque<LivenessResult>()

    init {
        require(windowSize > 0)
        require(minimumFrames in 1..windowSize)
    }

    /**
     * 添加一帧模型结果。
     *
     * 未达到 minimumFrames 时，
     * isLive 返回 null，表示暂时无法稳定判断。
     */
    @Synchronized
    fun add(
        result: LivenessResult
    ): StableLivenessResult {

        history.addLast(result)

        while (history.size > windowSize) {
            history.removeFirst()
        }

        val liveAverage =
            history.map { it.liveScore }.average().toFloat()

        val attackAverage =
            history.map { it.attackScore }.average().toFloat()

        if (history.size < minimumFrames) {
            return StableLivenessResult(
                isLive = null,
                liveScore = liveAverage,
                attackScore = attackAverage,
                frameCount = history.size,
                stable = false
            )
        }

        val liveCount =
            history.count { it.isLive }

        val attackCount =
            history.size - liveCount

        val stableLive = liveCount > attackCount

        return StableLivenessResult(
            isLive = stableLive,
            liveScore = liveAverage,
            attackScore = attackAverage,
            frameCount = history.size,
            stable = true
        )
    }

    /**
     * 人脸消失、切换人脸或摄像头关闭时调用。
     */
    @Synchronized
    fun reset() {
        history.clear()
    }

    @Synchronized
    fun size(): Int {
        return history.size
    }
}
