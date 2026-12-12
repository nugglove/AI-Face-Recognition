
package com.example.myapplication

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import kotlin.math.sqrt

data class FaceRecognitionResult(
    val name: String?,
    val similarity: Float,
    val isKnown: Boolean
)

enum class RegisterStatus {
    REGISTERED,
    UPDATED,
    DUPLICATE_FACE,
    NAME_ALREADY_EXISTS,
    INVALID_NAME,
    INVALID_FEATURE,
    NOT_INITIALIZED,
    SAVE_FAILED
}

data class RegisterResult(
    val status: RegisterStatus,
    val existingName: String? = null,
    val similarity: Float = 0f
)

data class DatabaseInitResult(
    val success: Boolean,
    val message: String
)

private data class FaceTemplate(
    val name: String,
    val feature: FloatArray,
    val consentAt: Long
)

object FaceDatabase {

    // 初始测试阈值，必须通过实际测试校准
    const val RECOGNITION_THRESHOLD = 0.5f
    const val DUPLICATE_FACE_THRESHOLD = 0.5f

    private const val FEATURE_SIZE = 512
    private const val JSON_VERSION = 1

    private val faceFeatures =
        mutableMapOf<String, FaceTemplate>()

    private var databaseFile: File? = null
    private var initialized = false

    private val lock = Any()

    /**
     * 初始化数据库。
     * 应用启动时调用一次。
     */
    fun initialize(context: Context): DatabaseInitResult =
        synchronized(lock) {

            if (initialized) {
                return@synchronized DatabaseInitResult(
                    true,
                    "人脸数据库已初始化"
                )
            }

            val directory = context.applicationContext.filesDir

            val file = File(directory, "face_database.json")
            val tempFile = File(directory, "face_database.json.tmp")
            val backupFile = File(directory, "face_database.json.bak")

            databaseFile = file

            try {
                // 上一次写入过程中如果发生异常，尝试恢复备份
                if (!file.exists() && backupFile.exists()) {
                    if (!backupFile.renameTo(file)) {
                        return@synchronized DatabaseInitResult(
                            false,
                            "无法恢复人脸数据库备份"
                        )
                    }
                }

                // 清理遗留临时文件
                if (tempFile.exists()) {
                    tempFile.delete()
                }

                faceFeatures.clear()

                if (!file.exists()) {
                    initialized = true

                    return@synchronized DatabaseInitResult(
                        true,
                        "尚无注册模板，已创建空数据库"
                    )
                }

                val jsonText = file.readText(
                    StandardCharsets.UTF_8
                )

                val root = JSONObject(jsonText)

                val version = root.optInt("version", -1)

                if (version != JSON_VERSION) {
                    return@synchronized DatabaseInitResult(
                        false,
                        "数据库版本不兼容，未覆盖原文件"
                    )
                }

                val users = root.getJSONArray("users")

                for (i in 0 until users.length()) {

                    val item = users.getJSONObject(i)

                    val name = item.getString("name").trim()

                    val consentAt = item.getLong("consentAt")

                    val featureArray =
                        item.getJSONArray("feature")

                    if (name.isBlank() ||
                        consentAt <= 0L ||
                        featureArray.length() != FEATURE_SIZE
                    ) {
                        throw IllegalStateException(
                            "第 ${i + 1} 条模板数据不完整"
                        )
                    }

                    if (faceFeatures.containsKey(name)) {
                        throw IllegalStateException(
                            "数据库存在重复姓名：$name"
                        )
                    }

                    val feature = FloatArray(FEATURE_SIZE)

                    for (j in 0 until FEATURE_SIZE) {

                        val value =
                            featureArray.getDouble(j).toFloat()

                        if (!value.isFinite()) {
                            throw IllegalStateException(
                                "人脸特征数据异常：$name"
                            )
                        }

                        feature[j] = value
                    }

                    if (!isValidFeature(feature)) {
                        throw IllegalStateException(
                            "人脸特征向量无效：$name"
                        )
                    }

                    faceFeatures[name] = FaceTemplate(
                        name = name,
                        feature = feature,
                        consentAt = consentAt
                    )
                }

                initialized = true

                DatabaseInitResult(
                    true,
                    "数据库加载成功，共 ${faceFeatures.size} 个人脸模板"
                )

            } catch (e: Exception) {

                faceFeatures.clear()
                initialized = false

                DatabaseInitResult(
                    false,
                    "数据库读取失败，原文件已保留：${e.message}"
                )
            }
        }

    fun isInitialized(): Boolean =
        synchronized(lock) {
            initialized
        }

    /**
     * 注册人脸。
     *
     * 同人同名：更新模板。
     * 同人异名：拒绝注册。
     * 不同人同名：拒绝注册。
     */
    fun register(
        name: String,
        feature: FloatArray,
        consentAtMillis: Long = System.currentTimeMillis()
    ): RegisterResult = synchronized(lock) {

        if (!initialized) {
            return@synchronized RegisterResult(
                RegisterStatus.NOT_INITIALIZED
            )
        }

        val cleanName = name.trim()

        if (cleanName.isBlank()) {
            return@synchronized RegisterResult(
                RegisterStatus.INVALID_NAME
            )
        }

        if (!isValidFeature(feature) || consentAtMillis <= 0L) {
            return@synchronized RegisterResult(
                RegisterStatus.INVALID_FEATURE
            )
        }

        // 先检查是否存在相同姓名
        val sameNameTemplate = faceFeatures[cleanName]

        if (sameNameTemplate != null) {

            val similarity = cosineSimilarity(
                feature,
                sameNameTemplate.feature
            )

            // 相同姓名但人脸不相似，不允许覆盖
            if (similarity < DUPLICATE_FACE_THRESHOLD) {

                return@synchronized RegisterResult(
                    status = RegisterStatus.NAME_ALREADY_EXISTS,
                    existingName = cleanName,
                    similarity = similarity
                )
            }

            // 相同姓名、相同人脸：更新模板
            val oldTemplate = sameNameTemplate

            faceFeatures[cleanName] = FaceTemplate(
                name = cleanName,
                feature = feature.copyOf(),
                consentAt = consentAtMillis
            )

            if (!saveLocked()) {

                faceFeatures[cleanName] = oldTemplate

                return@synchronized RegisterResult(
                    RegisterStatus.SAVE_FAILED
                )
            }

            return@synchronized RegisterResult(
                status = RegisterStatus.UPDATED,
                existingName = cleanName,
                similarity = similarity
            )
        }

        // 再检查该人脸是否已经使用其他姓名注册
        for ((registeredName, template) in faceFeatures) {

            val similarity = cosineSimilarity(
                feature,
                template.feature
            )

            if (similarity >= DUPLICATE_FACE_THRESHOLD) {

                return@synchronized RegisterResult(
                    status = RegisterStatus.DUPLICATE_FACE,
                    existingName = registeredName,
                    similarity = similarity
                )
            }
        }

        // 新人脸、新姓名：注册
        faceFeatures[cleanName] = FaceTemplate(
            name = cleanName,
            feature = feature.copyOf(),
            consentAt = consentAtMillis
        )

        if (!saveLocked()) {

            faceFeatures.remove(cleanName)

            return@synchronized RegisterResult(
                RegisterStatus.SAVE_FAILED
            )
        }

        RegisterResult(
            RegisterStatus.REGISTERED,
            existingName = cleanName
        )
    }

    /**
     * 删除指定人员模板。
     */
    fun delete(name: String): Boolean =
        synchronized(lock) {

            if (!initialized) return@synchronized false

            val removed = faceFeatures.remove(name)
                ?: return@synchronized false

            if (!saveLocked()) {
                faceFeatures[name] = removed
                return@synchronized false
            }

            true
        }

    /**
     * 获取指定人员特征。
     */
    fun getFeature(name: String): FloatArray? =
        synchronized(lock) {
            if (!initialized) return@synchronized null

            faceFeatures[name]?.feature?.copyOf()
        }

    fun contains(name: String): Boolean =
        synchronized(lock) {
            faceFeatures.containsKey(name)
        }

    fun size(): Int =
        synchronized(lock) {
            faceFeatures.size
        }

    fun getAllNames(): List<String> =
        synchronized(lock) {
            faceFeatures.keys.sorted()
        }

    /**
     * 查找最相似的人脸。
     */
    fun findMostSimilar(
        feature: FloatArray
    ): Pair<String, Float>? = synchronized(lock) {

        if (!initialized ||
            !isValidFeature(feature) ||
            faceFeatures.isEmpty()
        ) {
            return@synchronized null
        }

        var bestName: String? = null
        var bestSimilarity = -1f

        for ((name, template) in faceFeatures) {

            val similarity = cosineSimilarity(
                feature,
                template.feature
            )

            if (similarity > bestSimilarity) {
                bestSimilarity = similarity
                bestName = name
            }
        }

        bestName?.let {
            Pair(it, bestSimilarity)
        }
    }

    /**
     * 身份识别。
     * 未达到阈值时返回未知身份。
     */
    fun recognize(
        feature: FloatArray,
        threshold: Float = RECOGNITION_THRESHOLD
    ): FaceRecognitionResult? {

        if (threshold !in -1f..1f) return null

        val result = findMostSimilar(feature)
            ?: return null

        val name = result.first
        val similarity = result.second

        val isKnown = similarity >= threshold

        return FaceRecognitionResult(
            name = if (isKnown) name else null,
            similarity = similarity,
            isKnown = isKnown
        )
    }

    /**
     * 清空所有模板。
     */
    fun clear(): Boolean =
        synchronized(lock) {

            if (!initialized) return@synchronized false

            val oldData = faceFeatures.toMap()

            faceFeatures.clear()

            if (!saveLocked()) {
                faceFeatures.putAll(oldData)
                return@synchronized false
            }

            true
        }

    /**
     * 余弦相似度。
     */
    fun cosineSimilarity(
        feature1: FloatArray,
        feature2: FloatArray
    ): Float {

        if (feature1.size != feature2.size ||
            feature1.isEmpty()
        ) {
            return 0f
        }

        var dotProduct = 0.0
        var norm1 = 0.0
        var norm2 = 0.0

        for (i in feature1.indices) {

            val a = feature1[i].toDouble()
            val b = feature2[i].toDouble()

            dotProduct += a * b
            norm1 += a * a
            norm2 += b * b
        }

        if (norm1 == 0.0 || norm2 == 0.0) {
            return 0f
        }

        return (
                dotProduct / (sqrt(norm1) * sqrt(norm2))
                ).toFloat()
    }

    private fun isValidFeature(
        feature: FloatArray
    ): Boolean {

        if (feature.size != FEATURE_SIZE) return false

        if (feature.any { !it.isFinite() }) return false

        var norm = 0.0

        for (value in feature) {
            norm += value.toDouble() * value.toDouble()
        }

        return norm > 1e-12
    }

    /**
     * 保存 JSON。
     * 先写临时文件，再替换正式文件。
     */
    private fun saveLocked(): Boolean {

        if (!initialized) return false

        val file = databaseFile ?: return false

        val tempFile = File(
            file.parentFile,
            "face_database.json.tmp"
        )

        val backupFile = File(
            file.parentFile,
            "face_database.json.bak"
        )

        try {

            val users = JSONArray()

            for ((name, template) in faceFeatures) {

                val featureArray = JSONArray()

                template.feature.forEach { value ->
                    featureArray.put(value.toDouble())
                }

                val user = JSONObject().apply {
                    put("name", name)
                    put("consentAt", template.consentAt)
                    put("feature", featureArray)
                }

                users.put(user)
            }

            val root = JSONObject().apply {
                put("version", JSON_VERSION)
                put("users", users)
            }

            // 写入临时文件
            FileOutputStream(tempFile).use { output ->

                OutputStreamWriter(
                    output,
                    StandardCharsets.UTF_8
                ).use { writer ->

                    writer.write(root.toString())
                    writer.flush()
                    output.fd.sync()
                }
            }

            // 清理旧备份
            if (backupFile.exists()) {
                backupFile.delete()
            }

            // 先备份旧文件
            if (file.exists()) {
                if (!file.renameTo(backupFile)) {
                    return false
                }
            }

            // 临时文件替换正式文件
            if (!tempFile.renameTo(file)) {

                if (backupFile.exists()) {
                    backupFile.renameTo(file)
                }

                return false
            }

            // 新文件保存成功，删除旧备份
            if (backupFile.exists()) {
                backupFile.delete()
            }

            return true

        } catch (e: Exception) {

            if (tempFile.exists()) {
                tempFile.delete()
            }

            if (!file.exists() && backupFile.exists()) {
                backupFile.renameTo(file)
            }

            return false
        }
    }
}
