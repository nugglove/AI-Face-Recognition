
package com.example.myapplication

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

class LivenessPreprocessor {

    companion object {
        private const val INPUT_SIZE = 80
        private const val SCALE = 2.7f

        // 本次 App 运行期间只保存一张调试图片
        @Volatile
        private var debugImageSaved = false

        /**
         * 保存实际送入 MiniFASNet 的 80x80 图片。
         */
        private fun saveDebugInput(
            context: Context,
            bitmap: Bitmap
        ) {
            synchronized(this) {
                if (debugImageSaved) {
                    return
                }

                try {
                    val debugFile = File(
                        context.cacheDir,
                        "minifasnet_input.png"
                    )

                    FileOutputStream(debugFile).use { output ->
                        val success = bitmap.compress(
                            Bitmap.CompressFormat.PNG,
                            100,
                            output
                        )

                        if (!success) {
                            throw Exception("Bitmap PNG 保存失败")
                        }
                    }

                    debugImageSaved = true

                    Log.d(
                        "LivenessDebug",
                        "模型输入图片已保存：${debugFile.absolutePath}"
                    )

                } catch (e: Exception) {
                    Log.e(
                        "LivenessDebug",
                        "保存模型输入图片失败",
                        e
                    )
                }
            }
        }
    }

    /**
     * 输入：
     * bitmap：原始 RGB 人脸图像
     * faceBox：原始图像坐标系中的人脸框
     *
     * context：用于保存调试图片
     *
     * 输出：
     * RGB + NCHW + Float32 + -1~1
     */
    fun preprocess(
        bitmap: Bitmap,
        faceBox: RectF,
        context: Context
    ): FloatArray {

        require(!bitmap.isRecycled) {
            "输入 Bitmap 已被回收"
        }

        require(
            bitmap.width > 1 &&
                    bitmap.height > 1
        ) {
            "输入图像尺寸无效"
        }

        require(
            faceBox.width() > 0f &&
                    faceBox.height() > 0f
        ) {
            "人脸框无效"
        }

        val cropRect = calculateCropRect(
            bitmap.width,
            bitmap.height,
            faceBox
        )

        val cropBitmap = Bitmap.createBitmap(
            bitmap,
            cropRect.left,
            cropRect.top,
            cropRect.width(),
            cropRect.height()
        )

        Log.d(
            "LivenessDebug",
            "原图=${bitmap.width}x${bitmap.height}, " +
                    "人脸框=$faceBox, " +
                    "裁剪框=$cropRect, " +
                    "裁剪尺寸=${cropBitmap.width}x${cropBitmap.height}"
        )

        val resizedBitmap = Bitmap.createBitmap(
            INPUT_SIZE,
            INPUT_SIZE,
            Bitmap.Config.ARGB_8888
        )

        try {
            val canvas = Canvas(resizedBitmap)

            val paint = Paint(
                Paint.FILTER_BITMAP_FLAG or
                        Paint.ANTI_ALIAS_FLAG
            )

            canvas.drawBitmap(
                cropBitmap,
                null,
                Rect(0, 0, INPUT_SIZE, INPUT_SIZE),
                paint
            )

            Log.d(
                "LivenessDebug",
                "80x80 图像生成成功，输入尺寸=${INPUT_SIZE}x${INPUT_SIZE}"
            )

            // 保存实际送入模型的 80x80 图像
            saveDebugInput(
                context,
                resizedBitmap
            )

            // 转换为 RGB + NCHW + Float32 + 0~255
            return bitmapToNchwRgb(resizedBitmap)

        } finally {
            cropBitmap.recycle()
            resizedBitmap.recycle()
        }
    }

    /**
     * 按照 MiniFASNetV2 的 2.7 倍扩展规则裁剪。
     *
     * 以人脸框中心为中心扩展，
     * 保留原始人脸框宽高比例。
     */
    private fun calculateCropRect(
        imageWidth: Int,
        imageHeight: Int,
        faceBox: RectF
    ): Rect {

        val left = faceBox.left.coerceIn(
            0f,
            (imageWidth - 1).toFloat()
        )

        val top = faceBox.top.coerceIn(
            0f,
            (imageHeight - 1).toFloat()
        )

        val right = faceBox.right.coerceIn(
            0f,
            (imageWidth - 1).toFloat()
        )

        val bottom = faceBox.bottom.coerceIn(
            0f,
            (imageHeight - 1).toFloat()
        )

        val boxWidth = right - left
        val boxHeight = bottom - top

        require(
            boxWidth > 1f &&
                    boxHeight > 1f
        ) {
            "人脸框超出图像范围或尺寸过小"
        }

        // 如果 2.7 倍扩展超出图像尺寸，
        // 按照图像边界同比缩小扩展比例。
        val scale = min(
            SCALE,
            min(
                (imageWidth - 1).toFloat() / boxWidth,
                (imageHeight - 1).toFloat() / boxHeight
            )
        )

        val newWidth = boxWidth * scale
        val newHeight = boxHeight * scale

        val centerX = (left + right) / 2f
        val centerY = (top + bottom) / 2f

        var cropLeft = centerX - newWidth / 2f
        var cropRight = centerX + newWidth / 2f
        var cropTop = centerY - newHeight / 2f
        var cropBottom = centerY + newHeight / 2f

        // 超出左边界时向右平移
        if (cropLeft < 0f) {
            cropRight -= cropLeft
            cropLeft = 0f
        }

        // 超出上边界时向下平移
        if (cropTop < 0f) {
            cropBottom -= cropTop
            cropTop = 0f
        }

        // 超出右边界时向左平移
        if (cropRight > imageWidth - 1f) {
            val offset = cropRight - (imageWidth - 1f)
            cropLeft -= offset
            cropRight = imageWidth - 1f
        }

        // 超出下边界时向上平移
        if (cropBottom > imageHeight - 1f) {
            val offset = cropBottom - (imageHeight - 1f)
            cropTop -= offset
            cropBottom = imageHeight - 1f
        }

        val finalLeft = cropLeft.toInt().coerceIn(
            0,
            imageWidth - 2
        )

        val finalTop = cropTop.toInt().coerceIn(
            0,
            imageHeight - 2
        )

        val finalRight = (cropRight.toInt() + 1).coerceIn(
            finalLeft + 1,
            imageWidth
        )

        val finalBottom = (cropBottom.toInt() + 1).coerceIn(
            finalTop + 1,
            imageHeight
        )

        return Rect(
            finalLeft,
            finalTop,
            finalRight,
            finalBottom
        )
    }

    /**
     * Bitmap RGB 转 RGB NCHW，保留 0~255 原始像素值。
     *
     * RGB 顺序（与 MiniVision 官方训练一致）：
     * channel 0 = R
     * channel 1 = G
     * channel 2 = B
     *
     * 数值范围：0~255。
     * 该 ONNX 在导出时已把 Normalize(mean=0.5, std=0.5) 折叠进
     * 第一层卷积的权重，因此这里不能再做归一化，
     * 否则输入信号会被缩小 255 倍，网络输出退化成偏置值。
     */
    private fun bitmapToNchwRgb(
        bitmap: Bitmap
    ): FloatArray {

        val width = bitmap.width
        val height = bitmap.height
        val planeSize = width * height

        val output = FloatArray(3 * planeSize)

        val pixels = IntArray(planeSize)

        bitmap.getPixels(
            pixels,
            0,
            width,
            0,
            0,
            width,
            height
        )

        for (i in pixels.indices) {

            val color = pixels[i]

            val red = Color.red(color)
            val green = Color.green(color)
            val blue = Color.blue(color)

            output[i] = red.toFloat()
            output[planeSize + i] = green.toFloat()
            output[2 * planeSize + i] = blue.toFloat()
        }

        return output
    }
}
