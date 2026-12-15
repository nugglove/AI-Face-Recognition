package com.example.myapplication.ai

import android.os.Process
import com.example.myapplication.EdgeFaceModel
import com.example.myapplication.LivenessResult
import com.example.myapplication.MiniFASNetModel

/**
 * 一次活体推理的结果（屏蔽"同进程"与"IPC"两种来源的差异）。
 */
data class AiLivenessOutput(
    val isLive: Boolean,
    val liveScore: Float,
    val attackScore: Float,
    val probabilities: FloatArray,
    val predictedClass: Int,
    /** 推理耗时：同进程时是纯推理，IPC 时同样只算服务端推理，不含传输 */
    val inferenceMs: Float,
    /** 真正执行推理的进程 PID */
    val servicePid: Int,
    val viaIpc: Boolean
) {

    fun toLivenessResult(): LivenessResult = LivenessResult(
        isLive = isLive,
        liveScore = liveScore,
        attackScore = attackScore,
        probabilities = probabilities,
        predictedClass = predictedClass,
        inferenceTimeMs = inferenceMs.toDouble()
    )
}

/**
 * 推理入口抽象。
 *
 * 有了这一层，CameraPreview 不再关心模型到底在哪个进程里跑，
 * 单进程与双进程只是装配了不同实现，便于做对照实验。
 */
interface AiInference {

    /** 调试面板显示用："同进程" / "推理服务进程" */
    val label: String

    fun isReady(): Boolean

    /** 输入 3*80*80 NCHW、RGB、0~255 */
    fun runLiveness(tensor: FloatArray): AiLivenessOutput

    /** 输入 3*112*112 NCHW、RGB、[-1,1]，返回 512 维特征 */
    fun runFeature(tensor: FloatArray): FloatArray
}

/**
 * 单进程：直接用主进程里的模型对象推理。
 *
 * 模型是异步加载的，所以用 lambda 延迟取值，避免持有过期引用。
 */
class LocalAiInference(
    private val livenessProvider: () -> MiniFASNetModel?,
    private val featureProvider: () -> EdgeFaceModel?
) : AiInference {

    override val label: String = "同进程"

    override fun isReady(): Boolean =
        livenessProvider() != null && featureProvider() != null

    override fun runLiveness(tensor: FloatArray): AiLivenessOutput {

        val model = livenessProvider()
            ?: throw IllegalStateException("活体检测模型尚未加载")

        val result = model.predict(tensor)

        return AiLivenessOutput(
            isLive = result.isLive,
            liveScore = result.liveScore,
            attackScore = result.attackScore,
            probabilities = result.probabilities,
            predictedClass = result.predictedClass,
            inferenceMs = result.inferenceTimeMs.toFloat(),
            servicePid = Process.myPid(),
            viaIpc = false
        )
    }

    override fun runFeature(tensor: FloatArray): FloatArray {

        val model = featureProvider()
            ?: throw IllegalStateException("特征提取模型尚未加载")

        return model.extractFeature(tensor)
    }
}

/**
 * 双进程：把张量通过 Binder 发给 :ai 进程，拿回结果。
 */
class RemoteAiInference(
    private val client: AiServiceClient
) : AiInference {

    override val label: String = "推理服务进程"

    override fun isReady(): Boolean = client.isReady()

    override fun runLiveness(tensor: FloatArray): AiLivenessOutput =
        client.runLiveness(tensor)

    override fun runFeature(tensor: FloatArray): FloatArray =
        client.runFeature(tensor)
}
