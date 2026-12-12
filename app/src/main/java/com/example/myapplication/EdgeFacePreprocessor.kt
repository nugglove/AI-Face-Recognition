
package com.example.myapplication

import android.graphics.Bitmap

class EdgeFacePreprocessor {

    companion object {
        private const val INPUT_SIZE = 112
    }

    /**
     * 将已经对齐的 112×112 人脸图像
     * 转换为 EdgeFace 所需的 NCHW 输入数据
     */
    fun preprocess(alignedFace: Bitmap): FloatArray {

        require(
            alignedFace.width == INPUT_SIZE &&
                    alignedFace.height == INPUT_SIZE
        ) {
            "输入人脸图像必须为 112×112"
        }

        val inputData = FloatArray(
            1 * 3 * INPUT_SIZE * INPUT_SIZE
        )

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)

        alignedFace.getPixels(
            pixels,
            0,
            INPUT_SIZE,
            0,
            0,
            INPUT_SIZE,
            INPUT_SIZE
        )

        val channelSize = INPUT_SIZE * INPUT_SIZE

        for (y in 0 until INPUT_SIZE) {
            for (x in 0 until INPUT_SIZE) {

                val index = y * INPUT_SIZE + x
                val pixel = pixels[index]

                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF

                // RGB 顺序，归一化到 [-1, 1]
                inputData[index] =
                    (red - 127.5f) / 127.5f

                inputData[channelSize + index] =
                    (green - 127.5f) / 127.5f

                inputData[2 * channelSize + index] =
                    (blue - 127.5f) / 127.5f
            }
        }

        return inputData
    }
}
