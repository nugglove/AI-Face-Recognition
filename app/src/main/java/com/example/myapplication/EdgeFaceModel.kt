
package com.example.myapplication

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.FloatBuffer

class EdgeFaceModel(context: Context) {

    companion object {
        private const val TAG = "EdgeFace"
        private const val MODEL_PATH = "models/edgeface_xxs.onnx"
        private const val INPUT_SIZE = 112
        private const val INPUT_LENGTH = 3 * INPUT_SIZE * INPUT_SIZE
    }

    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val modelBytes = context.assets.open(MODEL_PATH).use {
            it.readBytes()
        }

        session = environment.createSession(
            modelBytes,
            OrtSession.SessionOptions()
        )

        Log.d(TAG, "EdgeFace 模型加载成功")

        session.inputInfo.forEach { (name, node) ->
            val tensorInfo = node.info as TensorInfo
            Log.d(
                TAG,
                "输入名称：$name，形状：${tensorInfo.shape.contentToString()}"
            )
        }

        session.outputInfo.forEach { (name, node) ->
            val tensorInfo = node.info as TensorInfo
            Log.d(
                TAG,
                "输出名称：$name，形状：${tensorInfo.shape.contentToString()}"
            )
        }
    }

    /**
     * 输入：112×112 人脸图像预处理后的 NCHW FloatArray
     * 输出：512 维人脸特征向量
     */

    fun extractFeature(inputData: FloatArray): FloatArray {

        require(inputData.size == INPUT_LENGTH) {
            "EdgeFace 输入数据长度错误：${inputData.size}，预期：$INPUT_LENGTH"
        }

        val startTime = System.nanoTime()

        val inputName = session.inputNames.first()
        val outputName = session.outputNames.first()

        val shape = longArrayOf(
            1,
            3,
            INPUT_SIZE.toLong(),
            INPUT_SIZE.toLong()
        )

        OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(inputData),
            shape
        ).use { inputTensor ->

            session.run(
                mapOf(inputName to inputTensor)
            ).use { result ->

                // 获取输出结果：兼容 Optional 返回值
                val outputObject = result.get(outputName)

                val outputTensor = when (outputObject) {
                    is java.util.Optional<*> -> {
                        outputObject.orElseThrow {
                            IllegalStateException("EdgeFace 输出为空")
                        } as? OnnxTensor
                            ?: throw IllegalStateException(
                                "EdgeFace 输出不是 OnnxTensor"
                            )
                    }

                    is OnnxTensor -> outputObject

                    else -> throw IllegalStateException(
                        "无法识别的输出类型：${outputObject?.javaClass?.name}"
                    )
                }

                val outputValue = outputTensor.value

                val features = when (outputValue) {
                    is Array<*> -> {
                        val firstRow = outputValue[0]

                        firstRow as? FloatArray
                            ?: throw IllegalStateException(
                                "EdgeFace 输出数据类型不符合预期"
                            )
                    }

                    else -> throw IllegalStateException(
                        "EdgeFace 输出格式不符合预期：${outputValue.javaClass.name}"
                    )
                }

                require(features.size == 512) {
                    "特征维度错误：${features.size}，预期：512"
                }

                val elapsedMs =
                    (System.nanoTime() - startTime) / 1_000_000.0

                Log.d(TAG, "EdgeFace 特征提取成功！")
                Log.d(TAG, "特征维度：${features.size}")
                Log.d(TAG, "推理耗时：${"%.2f".format(elapsedMs)} ms")
                Log.d(TAG, "特征向量前 10 个值：${features.take(10)}")

                return features
            }
        }
    }


    fun close() {
        session.close()
        Log.d(TAG, "EdgeFace 模型资源已释放")
    }
}
