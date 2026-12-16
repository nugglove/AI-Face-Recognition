
package com.example.myapplication

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

// 保存一次人脸检测结果
data class FaceDetection(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val confidence: Float,
    val keypoints: List<Pair<Float, Float>>
)

class ScrfdModel(context: Context) {

    // 获取 ONNX Runtime 环境
    private val ortEnvironment = OrtEnvironment.getEnvironment()

    // 保存模型推理会话
    private val session: OrtSession

    // 模型输入节点名称
    private val inputName = "input.1"

    // 标记模型是否已经关闭
    private var isClosed = false

    companion object {
        // 模型输入尺寸
        private const val INPUT_SIZE = 640

        // 人脸置信度阈值
        private const val SCORE_THRESHOLD = 0.5f

        // NMS 重叠阈值
        private const val NMS_THRESHOLD = 0.4f

        // SCRFD 的三个特征步长
        private val STRIDES = intArrayOf(8, 16, 32)

        // 每个网格位置的 Anchor 数量
        private const val NUM_ANCHORS = 2
    }

    init {
        // 从 assets 目录读取 ONNX 模型文件
        val modelBytes = context.assets
            .open("models/scrfd_500m_bnkps_shape640x640.onnx")
            .use { it.readBytes() }

        // 创建模型推理会话
        session = ortEnvironment.createSession(modelBytes)
    }

    // 获取模型输入节点名称
    fun getInputNames(): Set<String> {
        return session.inputNames
    }

    // 获取模型输出节点名称
    fun getOutputNames(): Set<String> {
        return session.outputNames
    }

    // 获取模型输入张量的形状
    fun getInputShape(): LongArray {
        val inputInfo = session.inputInfo[inputName]
            ?: throw IllegalStateException("找不到模型输入节点")

        val tensorInfo = inputInfo.info as? ai.onnxruntime.TensorInfo
            ?: throw IllegalStateException("模型输入不是 Tensor")

        return tensorInfo.shape
    }

    // 获取模型输入的数据类型
    fun getInputType(): String {
        val inputInfo = session.inputInfo[inputName]
            ?: throw IllegalStateException("找不到模型输入节点")

        return inputInfo.info.toString()
    }

    // 执行 SCRFD 模型推理并解析人脸。
    // 第二阶段异步流水线：允许多个工作线程并发调用同一 OrtSession。
    // ONNX Runtime 的 Session.Run 是线程安全的（多个 Run 可并发），
    // 这里保留 isClosed 检查，不再用 @Synchronized 把推理串行化。
    fun detect(inputData: FloatArray): List<FaceDetection> {

        // 检查模型是否已经关闭
        check(!isClosed) {
            "SCRFD 模型已经关闭"
        }

        // 检查输入数据长度
        require(inputData.size == 3 * INPUT_SIZE * INPUT_SIZE) {
            "模型输入数据长度错误：${inputData.size}"
        }

        // 创建输入张量
        val inputTensor = OnnxTensor.createTensor(
            ortEnvironment,
            FloatBuffer.wrap(inputData),
            longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        )

        try {
            // 执行模型推理
            val results = session.run(
                mapOf(inputName to inputTensor)
            )

            try {
                val candidates = mutableListOf<FaceDetection>()

                // 按步长读取三个检测层
                for (stride in STRIDES) {

                    val scoreTensor = results
                        .get("score_$stride")
                        .orElseThrow {
                            IllegalStateException("缺少 score_$stride 输出")
                        } as OnnxTensor

                    val bboxTensor = results
                        .get("bbox_$stride")
                        .orElseThrow {
                            IllegalStateException("缺少 bbox_$stride 输出")
                        } as OnnxTensor

                    val kpsTensor = results
                        .get("kps_$stride")
                        .orElseThrow {
                            IllegalStateException("缺少 kps_$stride 输出")
                        } as OnnxTensor

                    // 获取输出数据
                    val scores = scoreTensor.floatBuffer
                    val boxes = bboxTensor.floatBuffer
                    val keypoints = kpsTensor.floatBuffer

                    // 统计分数范围并找到最高分
                    var minScore = Float.MAX_VALUE
                    var maxScore = -Float.MAX_VALUE
                    var maxIndex = 0

                    for (i in 0 until scores.limit()) {
                        val score = scores.get(i)

                        minScore = minOf(minScore, score)

                        if (score > maxScore) {
                            maxScore = score
                            maxIndex = i
                        }
                    }

                    // 获取最高分对应的边界框
                    val maxBoxIndex = maxIndex * 4

                    Log.d(
                        "SCRFD",
                        "stride=$stride，分数范围：$minScore ~ $maxScore"
                    )

                    Log.d(
                        "SCRFD",
                        "stride=$stride，最高分=$maxScore，索引=$maxIndex"
                    )

                    Log.d(
                        "SCRFD",
                        "对应边界框：" +
                                "${boxes.get(maxBoxIndex)}, " +
                                "${boxes.get(maxBoxIndex + 1)}, " +
                                "${boxes.get(maxBoxIndex + 2)}, " +
                                "${boxes.get(maxBoxIndex + 3)}"
                    )

                    // 当前特征层的网格尺寸
                    val featureSize = INPUT_SIZE / stride

                    // 遍历所有网格位置
                    for (gridY in 0 until featureSize) {
                        for (gridX in 0 until featureSize) {

                            // 每个网格位置有两个 Anchor
                            for (anchor in 0 until NUM_ANCHORS) {

                                val index =
                                    (gridY * featureSize + gridX) *
                                            NUM_ANCHORS + anchor

                                // 读取人脸置信度
                                val score = scores.get(index)

                                // 过滤低置信度候选框
                                if (score < SCORE_THRESHOLD) {
                                    continue
                                }

                                // 计算 Anchor 中心点
                                val centerX = gridX * stride.toFloat()
                                val centerY = gridY * stride.toFloat()

                                // 读取边界框预测值
                                val boxIndex = index * 4

                                val left =
                                    boxes.get(boxIndex) * stride

                                val top =
                                    boxes.get(boxIndex + 1) * stride

                                val right =
                                    boxes.get(boxIndex + 2) * stride

                                val bottom =
                                    boxes.get(boxIndex + 3) * stride

                                // 解码人脸边界框
                                val x1 = (centerX - left)
                                    .coerceIn(0f, INPUT_SIZE.toFloat())

                                val y1 = (centerY - top)
                                    .coerceIn(0f, INPUT_SIZE.toFloat())

                                val x2 = (centerX + right)
                                    .coerceIn(0f, INPUT_SIZE.toFloat())

                                val y2 = (centerY + bottom)
                                    .coerceIn(0f, INPUT_SIZE.toFloat())

                                // 排除无效边界框
                                if (x2 <= x1 || y2 <= y1) {
                                    continue
                                }

                                // 读取五个人脸关键点
                                val points =
                                    mutableListOf<Pair<Float, Float>>()

                                val keypointIndex = index * 10

                                for (point in 0 until 5) {

                                    val pointX =
                                        centerX +
                                                keypoints.get(
                                                    keypointIndex + point * 2
                                                ) * stride

                                    val pointY =
                                        centerY +
                                                keypoints.get(
                                                    keypointIndex + point * 2 + 1
                                                ) * stride

                                    points.add(
                                        Pair(
                                            pointX.coerceIn(
                                                0f,
                                                INPUT_SIZE.toFloat()
                                            ),
                                            pointY.coerceIn(
                                                0f,
                                                INPUT_SIZE.toFloat()
                                            )
                                        )
                                    )
                                }

                                // 保存当前人脸检测结果
                                candidates.add(
                                    FaceDetection(
                                        x1 = x1,
                                        y1 = y1,
                                        x2 = x2,
                                        y2 = y2,
                                        confidence = score,
                                        keypoints = points
                                    )
                                )
                            }
                        }
                    }
                }

                // 使用 NMS 去除重复人脸框
                val detections = nonMaximumSuppression(candidates)

                Log.d(
                    "SCRFD",
                    "检测完成，候选人脸：${candidates.size}，最终人脸：${detections.size}"
                )

                return detections

            } finally {
                // 释放推理结果
                results.close()
            }

        } finally {
            // 释放输入张量
            inputTensor.close()
        }
    }

    // 非极大值抑制，去除重复的人脸框
    private fun nonMaximumSuppression(
        detections: List<FaceDetection>
    ): List<FaceDetection> {

        // 按置信度从高到低排序
        val sorted = detections.sortedByDescending {
            it.confidence
        }.toMutableList()

        val selected = mutableListOf<FaceDetection>()

        while (sorted.isNotEmpty()) {

            // 选择置信度最高的人脸
            val best = sorted.removeAt(0)
            selected.add(best)

            // 删除与当前人脸重叠度过高的候选框
            val iterator = sorted.iterator()

            while (iterator.hasNext()) {
                val current = iterator.next()

                if (calculateIoU(best, current) > NMS_THRESHOLD) {
                    iterator.remove()
                }
            }
        }

        return selected
    }

    // 计算两个边界框的交并比
    private fun calculateIoU(
        first: FaceDetection,
        second: FaceDetection
    ): Float {

        // 计算交集区域
        val intersectionX1 = maxOf(first.x1, second.x1)
        val intersectionY1 = maxOf(first.y1, second.y1)
        val intersectionX2 = minOf(first.x2, second.x2)
        val intersectionY2 = minOf(first.y2, second.y2)

        val intersectionWidth =
            maxOf(0f, intersectionX2 - intersectionX1)

        val intersectionHeight =
            maxOf(0f, intersectionY2 - intersectionY1)

        val intersectionArea =
            intersectionWidth * intersectionHeight

        // 计算两个边界框的面积
        val firstArea =
            (first.x2 - first.x1) * (first.y2 - first.y1)

        val secondArea =
            (second.x2 - second.x1) * (second.y2 - second.y1)

        // 计算并集面积
        val unionArea =
            firstArea + secondArea - intersectionArea

        if (unionArea <= 0f) {
            return 0f
        }

        return intersectionArea / unionArea
    }

    // 释放模型推理会话
    @Synchronized
    fun close() {
        if (!isClosed) {
            session.close()
            isClosed = true
            Log.d("SCRFD", "模型会话已关闭")
        }
    }
}
