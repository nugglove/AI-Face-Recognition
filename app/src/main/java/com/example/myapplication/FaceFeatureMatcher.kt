
package com.example.myapplication

import kotlin.math.sqrt

/**
 * 人脸特征相似度计算工具
 */
object FaceFeatureMatcher {

    /**
     * 计算两个特征向量的余弦相似度
     *
     * @param feature1 第一张人脸的特征向量
     * @param feature2 第二张人脸的特征向量
     * @return 余弦相似度，通常越接近 1 越相似
     */
    fun cosineSimilarity(
        feature1: FloatArray,
        feature2: FloatArray
    ): Float {

        require(feature1.size == feature2.size) {
            "两个特征向量维度不一致"
        }

        require(feature1.isNotEmpty()) {
            "特征向量不能为空"
        }

        var dotProduct = 0.0
        var norm1 = 0.0
        var norm2 = 0.0

        for (i in feature1.indices) {
            dotProduct += feature1[i] * feature2[i]
            norm1 += feature1[i] * feature1[i]
            norm2 += feature2[i] * feature2[i]
        }

        if (norm1 == 0.0 || norm2 == 0.0) {
            return 0f
        }

        return (
                dotProduct / (sqrt(norm1) * sqrt(norm2))
                ).toFloat()
    }
}
