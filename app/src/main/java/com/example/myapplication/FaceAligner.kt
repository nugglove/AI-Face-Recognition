
package com.example.myapplication

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.roundToInt

class FaceAligner {

    companion object {
        private const val SOURCE_SIZE = 640
        private const val TARGET_SIZE = 112

        // 标准 112×112 人脸五点模板
        // 顺序：左眼、右眼、鼻尖、左嘴角、右嘴角
        private val TARGET_POINTS = arrayOf(
            Pair(38.2946f, 51.6963f),
            Pair(73.5318f, 51.5014f),
            Pair(56.0252f, 71.7366f),
            Pair(41.5493f, 92.3655f),
            Pair(70.7299f, 92.2041f)
        )
    }

    /**
     * 将 SCRFD 的 640×640 输入数据
     * 根据人脸五个关键点对齐为 112×112
     */
    fun align(
        inputData: FloatArray,
        keypoints: List<Pair<Float, Float>>
    ): Bitmap {

        require(
            inputData.size == 3 * SOURCE_SIZE * SOURCE_SIZE
        ) {
            "输入数据尺寸错误"
        }

        require(keypoints.size == 5) {
            "必须提供五个人脸关键点"
        }

        val channelSize = SOURCE_SIZE * SOURCE_SIZE

        // 将 NCHW 数据恢复成 RGB Bitmap
        val pixels = IntArray(channelSize)

        for (i in 0 until channelSize) {

            // 恢复原始 RGB 像素值
            // ImagePreprocessor 使用 mean=127.5，std=128
            val red = (
                    inputData[i] * 128f + 127.5f
                    ).roundToInt().coerceIn(0, 255)

            val green = (
                    inputData[channelSize + i] * 128f + 127.5f
                    ).roundToInt().coerceIn(0, 255)

            val blue = (
                    inputData[2 * channelSize + i] * 128f + 127.5f
                    ).roundToInt().coerceIn(0, 255)

            pixels[i] =
                (0xFF shl 24) or
                        (red shl 16) or
                        (green shl 8) or
                        blue
        }

        val sourceBitmap = Bitmap.createBitmap(
            pixels,
            SOURCE_SIZE,
            SOURCE_SIZE,
            Bitmap.Config.ARGB_8888
        )

        try {

            // 计算五点相似变换矩阵
            val matrix = calculateTransform(
                keypoints,
                TARGET_POINTS.toList()
            )

            // 创建标准人脸图像
            val alignedBitmap = Bitmap.createBitmap(
                TARGET_SIZE,
                TARGET_SIZE,
                Bitmap.Config.ARGB_8888
            )

            val canvas = Canvas(alignedBitmap)

            val paint = Paint().apply {
                isAntiAlias = true
                isFilterBitmap = true
                isDither = true
            }

            canvas.drawBitmap(
                sourceBitmap,
                matrix,
                paint
            )

            return alignedBitmap

        } finally {
            sourceBitmap.recycle()
        }
    }

    /**
     * 根据五组对应点计算相似变换矩阵
     */
    private fun calculateTransform(
        sourcePoints: List<Pair<Float, Float>>,
        targetPoints: List<Pair<Float, Float>>
    ): Matrix {

        require(sourcePoints.size == 5 && targetPoints.size == 5)

        var sourceCenterX = 0f
        var sourceCenterY = 0f
        var targetCenterX = 0f
        var targetCenterY = 0f

        // 计算两组关键点的中心
        for (i in 0 until 5) {

            sourceCenterX += sourcePoints[i].first
            sourceCenterY += sourcePoints[i].second

            targetCenterX += targetPoints[i].first
            targetCenterY += targetPoints[i].second
        }

        sourceCenterX /= 5f
        sourceCenterY /= 5f
        targetCenterX /= 5f
        targetCenterY /= 5f

        var denominator = 0f
        var dot = 0f
        var cross = 0f

        // 最小二乘法计算旋转和缩放参数
        for (i in 0 until 5) {

            val sx = sourcePoints[i].first - sourceCenterX
            val sy = sourcePoints[i].second - sourceCenterY

            val tx = targetPoints[i].first - targetCenterX
            val ty = targetPoints[i].second - targetCenterY

            denominator += sx * sx + sy * sy

            dot += sx * tx + sy * ty

            cross += sx * ty - sy * tx
        }

        require(denominator > 0f) {
            "人脸关键点无效，无法计算对齐矩阵"
        }

        val a = dot / denominator
        val b = cross / denominator

        // 计算平移量
        val translateX =
            targetCenterX -
                    a * sourceCenterX +
                    b * sourceCenterY

        val translateY =
            targetCenterY -
                    b * sourceCenterX -
                    a * sourceCenterY

        // 构造 Android 仿射矩阵
        val matrix = Matrix()

        matrix.setValues(
            floatArrayOf(
                a, -b, translateX,
                b, a, translateY,
                0f, 0f, 1f
            )
        )

        return matrix
    }
}
