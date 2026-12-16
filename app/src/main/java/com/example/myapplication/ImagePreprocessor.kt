
package com.example.myapplication

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy
import android.util.Log
import kotlin.math.min

class ImagePreprocessor {

    companion object {
        private const val INPUT_SIZE = 640
    }

    data class PreprocessResult(
        val inputData: FloatArray,
        val scale: Float,
        val padX: Int,
        val padY: Int
    )

    fun preprocess(image: ImageProxy): PreprocessResult {

        val originalWidth = image.width
        val originalHeight = image.height
        val rotationDegrees = image.imageInfo.rotationDegrees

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

        val scale = min(
            INPUT_SIZE.toFloat() / width,
            INPUT_SIZE.toFloat() / height
        )

        val resizedWidth = (width * scale).toInt()
        val resizedHeight = (height * scale).toInt()

        val padX = (INPUT_SIZE - resizedWidth) / 2
        val padY = (INPUT_SIZE - resizedHeight) / 2

        val inputData = FloatArray(3 * INPUT_SIZE * INPUT_SIZE)

        val mean = floatArrayOf(127.5f, 127.5f, 127.5f)
        val std = floatArrayOf(128.0f, 128.0f, 128.0f)

        for (targetY in 0 until INPUT_SIZE) {
            for (targetX in 0 until INPUT_SIZE) {

                var red = 0f
                var green = 0f
                var blue = 0f

                if (
                    targetX >= padX &&
                    targetX < padX + resizedWidth &&
                    targetY >= padY &&
                    targetY < padY + resizedHeight
                ) {

                    val rotatedX = (
                            (targetX - padX) / scale
                            ).toInt().coerceIn(0, width - 1)

                    val rotatedY = (
                            (targetY - padY) / scale
                            ).toInt().coerceIn(0, height - 1)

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

                    val yIndex = sourceY * yRowStride + sourceX
                    val yValue = yBuffer.get(yIndex).toInt() and 0xFF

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

                    red = yValue + 1.402f * vValue
                    green = yValue -
                            0.344136f * uValue -
                            0.714136f * vValue
                    blue = yValue + 1.772f * uValue

                    red = red.coerceIn(0f, 255f)
                    green = green.coerceIn(0f, 255f)
                    blue = blue.coerceIn(0f, 255f)
                }

                val pixelIndex = targetY * INPUT_SIZE + targetX

                inputData[pixelIndex] =
                    (red - mean[0]) / std[0]

                inputData[INPUT_SIZE * INPUT_SIZE + pixelIndex] =
                    (green - mean[1]) / std[1]

                inputData[2 * INPUT_SIZE * INPUT_SIZE + pixelIndex] =
                    (blue - mean[2]) / std[2]
            }
        }

        return PreprocessResult(
            inputData = inputData,
            scale = scale,
            padX = padX,
            padY = padY
        )
    }

    /**
     * 第二阶段异步流水线用：从已经旋转好的 RGB Bitmap 生成 SCRFD 输入。
     * 坐标系与 toRotatedBitmap 输出一致，不再做旋转。
     * 归一化参数与 YUV 版本保持一致：RGB 0~255 → (x - 127.5) / 128。
     */
    fun preprocess(image: Bitmap): PreprocessResult {

        val width = image.width
        val height = image.height

        val pixels = IntArray(width * height)
        image.getPixels(pixels, 0, width, 0, 0, width, height)

        val scale = min(
            INPUT_SIZE.toFloat() / width,
            INPUT_SIZE.toFloat() / height
        )

        val resizedWidth = (width * scale).toInt()
        val resizedHeight = (height * scale).toInt()

        val padX = (INPUT_SIZE - resizedWidth) / 2
        val padY = (INPUT_SIZE - resizedHeight) / 2

        val inputData = FloatArray(3 * INPUT_SIZE * INPUT_SIZE)
        val planeSize = INPUT_SIZE * INPUT_SIZE
        val mean = 127.5f
        val std = 128.0f

        for (targetY in 0 until INPUT_SIZE) {
            for (targetX in 0 until INPUT_SIZE) {

                var red = 0f
                var green = 0f
                var blue = 0f

                if (
                    targetX >= padX &&
                    targetX < padX + resizedWidth &&
                    targetY >= padY &&
                    targetY < padY + resizedHeight
                ) {
                    val sourceX = (
                            (targetX - padX) / scale
                            ).toInt().coerceIn(0, width - 1)
                    val sourceY = (
                            (targetY - padY) / scale
                            ).toInt().coerceIn(0, height - 1)

                    val color = pixels[sourceY * width + sourceX]
                    red = ((color shr 16) and 0xFF).toFloat()
                    green = ((color shr 8) and 0xFF).toFloat()
                    blue = (color and 0xFF).toFloat()
                }

                val pixelIndex = targetY * INPUT_SIZE + targetX
                inputData[pixelIndex] = (red - mean) / std
                inputData[planeSize + pixelIndex] = (green - mean) / std
                inputData[2 * planeSize + pixelIndex] = (blue - mean) / std
            }
        }

        return PreprocessResult(
            inputData = inputData,
            scale = scale,
            padX = padX,
            padY = padY
        )
    }

    /**
     * 将 CameraX YUV 图像转换为旋转后的 RGB Bitmap。
     *
     * 返回图像的宽高与 SCRFD 预处理前的旋转图像坐标一致。
     * 调用方负责在使用完毕后 recycle()。
     */
    fun toRotatedBitmap(image: ImageProxy): Bitmap {

        val originalWidth = image.width
        val originalHeight = image.height
        val rotationDegrees = image.imageInfo.rotationDegrees

        val width: Int
        val height: Int

        if (rotationDegrees == 90 || rotationDegrees == 270) {
            width = originalHeight
            height = originalWidth
        } else {
            width = originalWidth
            height = originalHeight
        }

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

        val pixels = IntArray(width * height)

        for (rotatedY in 0 until height) {
            for (rotatedX in 0 until width) {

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

                val yIndex = sourceY * yRowStride + sourceX
                val yValue = yBuffer.get(yIndex).toInt() and 0xFF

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

                val red = (
                        yValue + 1.402f * vValue
                        ).toInt().coerceIn(0, 255)

                val green = (
                        yValue -
                                0.344136f * uValue -
                                0.714136f * vValue
                        ).toInt().coerceIn(0, 255)

                val blue = (
                        yValue + 1.772f * uValue
                        ).toInt().coerceIn(0, 255)

                pixels[rotatedY * width + rotatedX] =
                    android.graphics.Color.rgb(red, green, blue)
            }
        }

        return Bitmap.createBitmap(
            pixels,
            width,
            height,
            Bitmap.Config.ARGB_8888
        )
    }
}
