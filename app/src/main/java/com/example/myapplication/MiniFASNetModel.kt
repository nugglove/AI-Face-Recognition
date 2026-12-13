
package com.example.myapplication

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.FloatBuffer
import kotlin.math.exp

data class LivenessResult(
    val isLive: Boolean,
    val liveScore: Float,
    val attackScore: Float,
    val probabilities: FloatArray,
    val predictedClass: Int,
    val inferenceTimeMs: Double
)

class MiniFASNetModel(context: Context) {

    companion object {
        private const val TAG = "MiniFASNet"
        private const val MODEL_PATH = "models/minifasnet_v2.onnx"

        private const val INPUT_SIZE = 80
        private const val INPUT_LENGTH = 3 * INPUT_SIZE * INPUT_SIZE

        // MiniVision 官方 test.py：类别 1 为真人
        private const val LIVE_CLASS_INDEX = 1
        private const val OUTPUT_CLASSES = 3
    }

    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    private val inputName: String
    private val outputName: String

    init {
        val modelBytes = context.assets.open(MODEL_PATH).use {
            it.readBytes()
        }

        val options = OrtSession.SessionOptions()

        session = try {
            environment.createSession(modelBytes, options)
        } finally {
            options.close()
        }

        inputName = session.inputNames.firstOrNull()
            ?: throw IllegalStateException("MiniFASNet 输入节点不存在")

        outputName = session.outputNames.firstOrNull()
            ?: throw IllegalStateException("MiniFASNet 输出节点不存在")

        Log.d(TAG, "MiniFASNetV2 加载成功")

        session.inputInfo.forEach { (name, node) ->
            val info = node.info as TensorInfo
            Log.d(
                TAG,
                "输入：$name，形状：${info.shape.contentToString()}"
            )
        }

        session.outputInfo.forEach { (name, node) ->
            val info = node.info as TensorInfo
            Log.d(
                TAG,
                "输出：$name，形状：${info.shape.contentToString()}"
            )
        }
    }

    /**
     * inputData:
     * 80×80 RGB、Float32、NCHW、范围 0~255（原始像素值）
     *
     * 该 ONNX 导出时已把 Normalize(mean=0.5, std=0.5) 折进第一层卷积，
     * 所以这里直接喂 0~255，不能再做归一化。
     */
    fun predict(inputData: FloatArray): LivenessResult {

        require(inputData.size == INPUT_LENGTH) {
            "输入长度错误：${inputData.size}，预期：$INPUT_LENGTH"
        }

        require(inputData.all {
            it.isFinite() && it in 0f..255f
        }) {
            "输入必须是 0~255 范围内的有限数值"
        }

        val startTime = System.nanoTime()

        val shape = longArrayOf(
            1, 3,
            INPUT_SIZE.toLong(),
            INPUT_SIZE.toLong()
        )

        val rawScores = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(inputData),
            shape
        ).use { inputTensor ->

            session.run(
                mapOf(inputName to inputTensor)
            ).use { result ->

                val outputObject = result.get(outputName)

                val outputTensor = when (outputObject) {
                    is java.util.Optional<*> -> {
                        outputObject.orElseThrow {
                            IllegalStateException("MiniFASNet 输出为空")
                        } as? OnnxTensor
                            ?: throw IllegalStateException(
                                "MiniFASNet 输出不是 OnnxTensor"
                            )
                    }

                    is OnnxTensor -> outputObject

                    else -> throw IllegalStateException(
                        "无法识别的输出类型：${outputObject?.javaClass?.name}"
                    )
                }

                when (val value = outputTensor.value) {
                    is Array<*> -> {
                        value.firstOrNull() as? FloatArray
                            ?: throw IllegalStateException(
                                "MiniFASNet 输出数据格式错误"
                            )
                    }

                    is FloatArray -> value

                    else -> throw IllegalStateException(
                        "不支持的输出格式：${value?.javaClass?.name}"
                    )
                }
            }
        }

        require(rawScores.size == OUTPUT_CLASSES) {
            "输出类别数错误：${rawScores.size}，预期：$OUTPUT_CLASSES"
        }

        require(rawScores.all { it.isFinite() }) {
            "模型输出包含 NaN 或 Infinity"
        }

        // 兼容两种情况：
        // 1. ONNX 输出已经是概率
        // 2. ONNX 输出是 logits，需要 Softmax
        Log.d(TAG, "ONNX 原始输出：${rawScores.contentToString()}")
        Log.d(TAG, "ONNX 原始输出总和：${rawScores.sum()}")
        val probabilities = normalizeOutput(rawScores)

        // 官方规则：argmax == 1 为真人
        val predictedClass = probabilities.indices.maxByOrNull {
            probabilities[it]
        } ?: throw IllegalStateException("分类结果为空")

        val liveScore = probabilities[LIVE_CLASS_INDEX]
        val attackScore = probabilities[0] + probabilities[2]

        val elapsedMs =
            (System.nanoTime() - startTime) / 1_000_000.0

        val result = LivenessResult(
            isLive = predictedClass == LIVE_CLASS_INDEX,
            liveScore = liveScore,
            attackScore = attackScore,
            probabilities = probabilities,
            predictedClass = predictedClass,
            inferenceTimeMs = elapsedMs
        )

        Log.d(TAG, "分类结果：${if (result.isLive) "真人" else "疑似攻击"}")
        Log.d(TAG, "真人分数：${result.liveScore}")
        Log.d(TAG, "攻击风险：${result.attackScore}")
        Log.d(TAG, "类别概率：${probabilities.contentToString()}")
        Log.d(TAG, "推理耗时：${"%.2f".format(elapsedMs)} ms")

        return result
    }

    /**
     * 如果输出已经是概率，则直接使用。
     * 如果输出是 logits，则执行 Softmax。
     */
    private fun normalizeOutput(scores: FloatArray): FloatArray {

        val sum = scores.sum()

        val alreadyProbabilities =
            scores.all { it in 0f..1f } &&
                    kotlin.math.abs(sum - 1f) < 0.001f

        if (alreadyProbabilities) {
            return scores.copyOf()
        }

        val maxScore = scores.maxOrNull()
            ?: throw IllegalStateException("模型输出为空")

        val exps = scores.map {
            exp((it - maxScore).toDouble())
        }

        val total = exps.sum()

        require(total.isFinite() && total > 0.0) {
            "Softmax 计算失败"
        }

        return exps.map {
            (it / total).toFloat()
        }.toFloatArray()
    }

    fun close() {
        session.close()
        Log.d(TAG, "MiniFASNet 模型资源已释放")
    }
}
