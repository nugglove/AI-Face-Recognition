
package com.example.myapplication

import androidx.camera.core.ImageProxy
import android.util.Log
import kotlin.math.min

class ImagePreprocessor {

    companion object {
        // SCRFD 模型要求的输入尺寸
        private const val INPUT_SIZE = 640
    }

    // 保存图像缩放后的实际尺寸
    data class PreprocessResult(
        val inputData: FloatArray,
        val scale: Float,
        val padX: Int,
        val padY: Int
    )

    // 将 CameraX 的 YUV 图像转换为模型输入数据
    fun preprocess(image: ImageProxy): PreprocessResult {

        // 获取摄像头原始图像尺寸
        val originalWidth = image.width
        val originalHeight = image.height

        // 获取图像旋转角度
        val rotationDegrees = image.imageInfo.rotationDegrees

        // 根据旋转角度确定旋转后的图像尺寸
        val width: Int
        val height: Int

        if (rotationDegrees == 90 || rotationDegrees == 270) {
            width = originalHeight
            height = originalWidth
        } else {
            width = originalWidth
            height = originalHeight
        }

        Log.d(
            "PREPROCESS",
            "宽度：$width，高度：$height，旋转角度：$rotationDegrees"
        )

        // 获取 YUV 三个图像平面
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride

        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride

        // 计算等比例缩放比例
        val scale = min(
            INPUT_SIZE.toFloat() / width,
            INPUT_SIZE.toFloat() / height
        )

        val resizedWidth = (width * scale).toInt()
        val resizedHeight = (height * scale).toInt()

        // 计算填充区域，使图像保持正方形
        val padX = (INPUT_SIZE - resizedWidth) / 2
        val padY = (INPUT_SIZE - resizedHeight) / 2

        // 创建 NCHW 格式的 RGB 输入数组
        val inputData = FloatArray(
            3 * INPUT_SIZE * INPUT_SIZE
        )

        // SCRFD 常用的 RGB 通道均值
        val mean = floatArrayOf(127.5f, 127.5f, 127.5f)

        // SCRFD 常用的 RGB 通道缩放系数
        val std = floatArrayOf(128.0f, 128.0f, 128.0f)

        // 遍历模型输入图像的每个像素
        for (targetY in 0 until INPUT_SIZE) {
            for (targetX in 0 until INPUT_SIZE) {

                // 默认填充黑色区域
                var red = 0f
                var green = 0f
                var blue = 0f

                // 判断当前像素是否位于原图缩放区域
                if (
                    targetX >= padX &&
                    targetX < padX + resizedWidth &&
                    targetY >= padY &&
                    targetY < padY + resizedHeight
                ) {

                    // 计算旋转后图像中的坐标
                    val rotatedX = (
                            (targetX - padX) / scale
                            ).toInt().coerceIn(0, width - 1)

                    val rotatedY = (
                            (targetY - padY) / scale
                            ).toInt().coerceIn(0, height - 1)

                    // 将旋转后的坐标映射回摄像头原始图像
                    val sourceX: Int
                    val sourceY: Int

                    when (rotationDegrees) {
                        90 -> {
                            sourceX = rotatedY
                            sourceY = originalHeight - 1 - rotatedX
                        }

                        180 -> {
                            sourceX = originalWidth - 1 - rotatedX
                            sourceY = originalHeight - 1 - rotatedY
                        }

                        270 -> {
                            sourceX = originalWidth - 1 - rotatedY
                            sourceY = rotatedX
                        }

                        else -> {
                            sourceX = rotatedX
                            sourceY = rotatedY
                        }
                    }

                    // 读取 Y 分量
                    val yIndex =
                        sourceY * yRowStride + sourceX

                    val yValue =
                        yBuffer.get(yIndex).toInt() and 0xFF

                    // 读取 U、V 分量
                    val uIndex =
                        (sourceY / 2) * uRowStride +
                                (sourceX / 2) * uPixelStride

                    val vIndex =
                        (sourceY / 2) * vRowStride +
                                (sourceX / 2) * vPixelStride

                    val uValue =
                        (uBuffer.get(uIndex).toInt() and 0xFF) - 128

                    val vValue =
                        (vBuffer.get(vIndex).toInt() and 0xFF) - 128

                    // YUV 转 RGB
                    red = yValue + 1.402f * vValue
                    green = yValue -
                            0.344136f * uValue -
                            0.714136f * vValue
                    blue = yValue + 1.772f * uValue

                    // 限制 RGB 数值范围
                    red = red.coerceIn(0f, 255f)
                    green = green.coerceIn(0f, 255f)
                    blue = blue.coerceIn(0f, 255f)
                }

                // 计算 NCHW 格式中的像素索引
                val pixelIndex =
                    targetY * INPUT_SIZE + targetX

                // RGB 归一化并写入对应通道
                inputData[pixelIndex] =
                    (red - mean[0]) / std[0]

                inputData[INPUT_SIZE * INPUT_SIZE + pixelIndex] =
                    (green - mean[1]) / std[1]

                inputData[2 * INPUT_SIZE * INPUT_SIZE + pixelIndex] =
                    (blue - mean[2]) / std[2]
            }
        }

        // 返回模型输入数据以及缩放、填充信息
        return PreprocessResult(
            inputData = inputData,
            scale = scale,
            padX = padX,
            padY = padY
        )
    }
}
