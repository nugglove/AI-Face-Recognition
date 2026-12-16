
package com.example.myapplication

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.myapplication.ai.AiInference
import com.example.myapplication.perf.FrameSample
import com.example.myapplication.perf.OsRuntime
import com.example.myapplication.perf.traceSection
import com.example.myapplication.scheduler.AiExecutor
import java.util.concurrent.Executors

private data class FaceOverlayState(
    val detections: List<FaceDetection> = emptyList(),
    val scale: Float = 1f,
    val padX: Int = 0,
    val padY: Int = 0,
    val imageWidth: Int = 640,
    val imageHeight: Int = 480,
    val preprocessTime: Float = 0f,
    val detectionTime: Float = 0f,
    val totalTime: Float = 0f,
    val liveness: StableLivenessResult? = null,
    val livenessTime: Float = 0f
)

@Composable
fun CameraPreview(
    modifier: Modifier = Modifier,
    scrfdModel: ScrfdModel? = null,
    aiInference: AiInference? = null,
    onFaceFeatureExtracted: (FloatArray) -> Unit = {},
    onFaceLost: () -> Unit = {},
    onLivenessChanged: (StableLivenessResult?) -> Unit = {}
) {

    val context = LocalContext.current

    if (
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) != PackageManager.PERMISSION_GRANTED
    ) {
        Text("尚未获得摄像头权限")
        return
    }

    val lifecycleOwner = context as LifecycleOwner

    var overlayState by remember {
        mutableStateOf(FaceOverlayState())
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode =
                PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    val preprocessor = remember {
        ImagePreprocessor()
    }

    val faceAligner = remember {
        FaceAligner()
    }

    val edgeFacePreprocessor = remember {
        EdgeFacePreprocessor()
    }

    val livenessPreprocessor = remember {
        LivenessPreprocessor()
    }

    val currentFeatureCallback =
        rememberUpdatedState(onFaceFeatureExtracted)

    val currentFaceLostCallback =
        rememberUpdatedState(onFaceLost)

    val currentLivenessCallback =
        rememberUpdatedState(onLivenessChanged)

    DisposableEffect(
        lifecycleOwner,
        previewView,
        scrfdModel,
        aiInference
    ) {

        val analysisExecutor =
            Executors.newSingleThreadExecutor(
                AiExecutor.namedThreadFactory("cam-analyzer-")
            )

        val mainExecutor =
            ContextCompat.getMainExecutor(context)

        val cameraProviderFuture =
            ProcessCameraProvider.getInstance(context)

        var imageAnalysis: ImageAnalysis? = null
        var isDisposed = false

        // 以下变量只在 analyzer 单线程中访问
        var lastFeatureAttemptTime = 0L
        var lastLivenessAttemptTime = 0L

        var faceWasDetected = false
        var livenessUnavailableReported = false

        var latestLiveness: StableLivenessResult? = null
        var latestLivenessTime = 0L
        var lastLivenessInferenceTime = 0f

        var lastTrackedFaceRect: RectF? = null

        val livenessStabilizer = LivenessStabilizer(
            windowSize = 5,
            minimumFrames = 3
        )

        fun publishLiveness(result: StableLivenessResult?) {
            mainExecutor.execute {
                if (!isDisposed) {
                    currentLivenessCallback.value(result)
                }
            }
        }

        fun resetLiveness() {
            latestLiveness = null
            latestLivenessTime = 0L
            lastLivenessInferenceTime = 0f
            livenessStabilizer.reset()
            lastTrackedFaceRect = null
            publishLiveness(null)
        }

        if (scrfdModel == null) {
            overlayState = FaceOverlayState()
        }

        cameraProviderFuture.addListener({

            if (isDisposed) return@addListener

            try {

                val provider = cameraProviderFuture.get()

                val preview = Preview.Builder().build()
                preview.surfaceProvider = previewView.surfaceProvider

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(
                        ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                    )
                    .build()

                imageAnalysis = analysis

                analysis.setAnalyzer(analysisExecutor) { imageProxy ->

                    val gate = OsRuntime.frameGate

                    if (!gate.tryEnter()) {

                        imageProxy.close()
                        return@setAnalyzer
                    }

                    val frameId = OsRuntime.metrics.nextFrameId()

                    val callbackStartNs =
                        SystemClock.elapsedRealtimeNanos()

                    var livenessTotalMs = 0f
                    var livenessModelMs = 0f
                    var featureTotalMs = 0f

                    try {

                        val totalStart = callbackStartNs

                        val rotationDegrees =
                            imageProxy.imageInfo.rotationDegrees

                        val rotatedWidth: Int
                        val rotatedHeight: Int

                        if (
                            rotationDegrees == 90 ||
                            rotationDegrees == 270
                        ) {
                            rotatedWidth = imageProxy.height
                            rotatedHeight = imageProxy.width
                        } else {
                            rotatedWidth = imageProxy.width
                            rotatedHeight = imageProxy.height
                        }

                        // 1. SCRFD 图像预处理
                        val preprocessStart =
                            SystemClock.elapsedRealtimeNanos()

                        val result = traceSection("cam.preprocess") {
                            preprocessor.preprocess(imageProxy)
                        }

                        val preprocessEnd =
                            SystemClock.elapsedRealtimeNanos()

                        val preprocessTime =
                            (preprocessEnd - preprocessStart) /
                                    1_000_000f

                        // 2. SCRFD 人脸检测
                        val detectionStart =
                            SystemClock.elapsedRealtimeNanos()

                        val detections = traceSection("ai.detect") {
                            OsRuntime.aiExecutor.call {
                                traceSection("ai-detect-work") {
                                    scrfdModel?.detect(result.inputData)
                                        ?: emptyList<FaceDetection>()
                                }
                            }
                        }

                        val detectionEnd =
                            SystemClock.elapsedRealtimeNanos()

                        val detectionTime =
                            (detectionEnd - detectionStart) /
                                    1_000_000f

                        val now =
                            SystemClock.elapsedRealtime()

                        // 3. 人脸消失处理
                        if (detections.isEmpty()) {

                            if (faceWasDetected) {

                                faceWasDetected = false

                                resetLiveness()

                                mainExecutor.execute {
                                    if (!isDisposed) {
                                        currentFaceLostCallback.value()
                                    }
                                }

                            } else if (latestLiveness != null) {
                                resetLiveness()
                            }

                            lastLivenessAttemptTime = 0L
                            lastFeatureAttemptTime = 0L
                            lastTrackedFaceRect = null

                        } else {

                            faceWasDetected = true
                        }

                        // 4. 选择置信度最高的人脸
                        val selectedFace =
                            detections.maxByOrNull {
                                it.confidence
                            }

                        // 将 SCRFD 坐标还原为旋转后的原图坐标
                        val faceRect = selectedFace?.let { face ->

                            RectF(
                                (face.x1 - result.padX) / result.scale,
                                (face.y1 - result.padY) / result.scale,
                                (face.x2 - result.padX) / result.scale,
                                (face.y2 - result.padY) / result.scale
                            )
                        }

                        // 5. 检查当前人脸是否发生明显切换
                        if (faceRect != null) {

                            val previousRect = lastTrackedFaceRect

                            if (previousRect != null) {

                                val dx =
                                    faceRect.centerX() -
                                            previousRect.centerX()

                                val dy =
                                    faceRect.centerY() -
                                            previousRect.centerY()

                                val distance =
                                    kotlin.math.sqrt(
                                        dx * dx + dy * dy
                                    )

                                val referenceSize =
                                    maxOf(
                                        previousRect.width(),
                                        previousRect.height(),
                                        faceRect.width(),
                                        faceRect.height()
                                    )

                                if (
                                    referenceSize > 0f &&
                                    distance > referenceSize * 1.2f
                                ) {

                                    Log.d(
                                        "Liveness",
                                        "检测到人脸位置明显变化，重置活体历史"
                                    )

                                    resetLiveness()
                                    lastLivenessAttemptTime = 0L
                                    lastFeatureAttemptTime = 0L
                                }
                            }

                            lastTrackedFaceRect =
                                RectF(faceRect)
                        }

                        // 6. MiniFASNetV2 活体检测
                        if (
                            selectedFace != null &&
                            faceRect != null &&
                            aiInference?.isReady() == true &&
                            now - lastLivenessAttemptTime >= 200L
                        ) {

                            lastLivenessAttemptTime = now

                            var rotatedBitmap:
                                    android.graphics.Bitmap? = null

                            try {

                                val currentBitmap =
                                    preprocessor.toRotatedBitmap(imageProxy)

                                rotatedBitmap = currentBitmap

                                // 调试日志：检查旋转后的图像尺寸和人脸框
                                Log.d(
                                    "LivenessDebug",
                                    "旋转后Bitmap=${currentBitmap.width}x${currentBitmap.height}, " +
                                            "SCRFD还原人脸框=$faceRect, " +
                                            "旋转角度=$rotationDegrees"
                                )

                                // 调试日志：检查人脸框是否落在图像范围内
                                Log.d(
                                    "LivenessDebug",
                                    "人脸框范围检查：" +
                                            "left=${faceRect.left}, " +
                                            "top=${faceRect.top}, " +
                                            "right=${faceRect.right}, " +
                                            "bottom=${faceRect.bottom}, " +
                                            "图像宽高=${currentBitmap.width}x${currentBitmap.height}"
                                )

                                val livenessStart =
                                    SystemClock.elapsedRealtimeNanos()

                                // 注意：这里传入 context
                                val livenessInput = traceSection("cam.livenessPre") {
                                    livenessPreprocessor.preprocess(
                                        context = context,
                                        bitmap = currentBitmap,
                                        faceBox = faceRect
                                    )
                                }

                                // 走 AiInference：单进程模式直接调用本地模型，
                                // 双进程模式则是一次 Binder 调用，耗时里含 IPC 开销
                                val inference = aiInference
                                    ?: throw IllegalStateException("推理后端尚未就绪")

                                val rawAi = traceSection("ai.liveness") {
                                    OsRuntime.aiExecutor.call {
                                        traceSection("ai-liveness-work") {
                                            inference.runLiveness(livenessInput)
                                        }
                                    }
                                }

                                val rawResult = rawAi.toLivenessResult()

                                livenessModelMs = rawAi.inferenceMs

                                Log.d(
                                    "MiniFASNet",
                                    "预测类别=${rawResult.predictedClass}, " +
                                            "真人分数=${rawResult.liveScore}, " +
                                            "攻击分数=${rawResult.attackScore}, " +
                                            "全部概率=${rawResult.probabilities.joinToString()}"
                                )

                                val livenessEnd =
                                    SystemClock.elapsedRealtimeNanos()

                                livenessTotalMs =
                                    (livenessEnd - livenessStart) /
                                            1_000_000f

                                lastLivenessInferenceTime =
                                    livenessTotalMs

                                val stableResult =
                                    livenessStabilizer.add(rawResult)

                                latestLiveness = stableResult
                                latestLivenessTime =
                                    SystemClock.elapsedRealtime()

                                publishLiveness(stableResult)

                                Log.d(
                                    "Liveness",
                                    "真人分数：${rawResult.liveScore}，" +
                                            "攻击风险：${rawResult.attackScore}，" +
                                            "稳定：${stableResult.stable}，" +
                                            "真人判定：${stableResult.isLive}"
                                )

                            } catch (e: Exception) {

                                Log.e(
                                    "Liveness",
                                    "活体检测失败，清除之前的活体结果",
                                    e
                                )

                                resetLiveness()

                            } finally {
                                rotatedBitmap?.recycle()
                            }
                        }

                        // 模型未加载时，不允许进入活体通过状态
                        if (
                            detections.isNotEmpty() &&
                            aiInference?.isReady() != true &&
                            !livenessUnavailableReported
                        ) {

                            livenessUnavailableReported = true

                            latestLiveness = null
                            latestLivenessTime = 0L

                            publishLiveness(null)
                        }

                        // 7. 检查活体结果是否过期
                        val livenessNow =
                            SystemClock.elapsedRealtime()

                        if (
                            latestLiveness != null &&
                            livenessNow - latestLivenessTime > 1200L
                        ) {

                            Log.w(
                                "Liveness",
                                "活体结果已过期，撤销真人状态"
                            )

                            resetLiveness()
                        }

                        val displayedLiveness =
                            latestLiveness

                        val displayedLivenessTime =
                            if (displayedLiveness != null) {
                                lastLivenessInferenceTime
                            } else {
                                0f
                            }

                        // 8. 只有稳定判定为真人才允许提取特征
                        val isCurrentlyLive =
                            displayedLiveness?.stable == true &&
                                    displayedLiveness.isLive == true &&
                                    livenessNow - latestLivenessTime <= 1200L

                        // 9. EdgeFace 特征提取
                        val featureNow =
                            SystemClock.elapsedRealtime()

                        if (
                            selectedFace != null &&
                            isCurrentlyLive &&
                            scrfdModel != null &&
                            aiInference?.isReady() == true &&
                            featureNow - lastFeatureAttemptTime >= 1000L
                        ) {

                            lastFeatureAttemptTime = featureNow

                            try {

                                Log.d(
                                    "EdgeFace",
                                    "活体通过，开始提取人脸特征"
                                )

                                val alignedFace =
                                    faceAligner.align(
                                        result.inputData,
                                        selectedFace.keypoints
                                    )

                                try {

                                    val edgeFaceInput =
                                        edgeFacePreprocessor.preprocess(
                                            alignedFace
                                        )

                                    val featureInference =
                                        aiInference ?: throw IllegalStateException(
                                            "推理后端尚未就绪"
                                        )

                                    val inferenceStart =
                                        SystemClock.elapsedRealtimeNanos()

                                    val features = traceSection("ai.feature") {
                                        OsRuntime.aiExecutor.call {
                                            traceSection("ai-feature-work") {
                                                featureInference.runFeature(
                                                    edgeFaceInput
                                                )
                                            }
                                        }
                                    }

                                    val inferenceEnd =
                                        SystemClock.elapsedRealtimeNanos()

                                    val inferenceTime =
                                        (inferenceEnd - inferenceStart) /
                                                1_000_000f

                                    featureTotalMs = inferenceTime

                                    if (
                                        features.size == 512 &&
                                        features.all { it.isFinite() }
                                    ) {

                                        val latestCheck =
                                            latestLiveness

                                        val stillLive =
                                            latestCheck?.stable == true &&
                                                    latestCheck.isLive == true &&
                                                    SystemClock.elapsedRealtime() -
                                                    latestLivenessTime <= 1200L

                                        if (stillLive) {

                                            Log.d(
                                                "EdgeFace",
                                                "特征提取成功，维度：${features.size}"
                                            )

                                            Log.d(
                                                "EdgeFace",
                                                "推理耗时：${"%.2f".format(inferenceTime)} ms"
                                            )

                                            mainExecutor.execute {
                                                if (!isDisposed) {
                                                    currentFeatureCallback.value(
                                                        features.copyOf()
                                                    )
                                                }
                                            }
                                        }
                                    }

                                } finally {
                                    alignedFace.recycle()
                                }

                            } catch (e: Exception) {

                                Log.e(
                                    "EdgeFace",
                                    "人脸对齐或特征提取失败",
                                    e
                                )
                            }
                        }

                        // 10. 总耗时
                        val totalEnd =
                            SystemClock.elapsedRealtimeNanos()

                        val totalTime =
                            (totalEnd - totalStart) /
                                    1_000_000f

                        OsRuntime.metrics.recordFrame(
                            FrameSample(
                                frameId = frameId,
                                startNs = totalStart,
                                preprocessMs = preprocessTime,
                                detectMs = detectionTime,
                                livenessMs = livenessTotalMs,
                                livenessModelMs = livenessModelMs,
                                featureMs = featureTotalMs,
                                totalMs = totalTime,
                                analyzedAtNs = totalEnd,
                                threadName = Thread.currentThread().name,
                                threadConfig = OsRuntime.aiExecutor.configuredThreads(),
                                gatePermits = gate.permits,
                                mode = aiInference?.label ?: "未就绪"
                            )
                        )

                        val newState = FaceOverlayState(
                            detections = detections,
                            scale = result.scale,
                            padX = result.padX,
                            padY = result.padY,
                            imageWidth = rotatedWidth,
                            imageHeight = rotatedHeight,
                            preprocessTime = preprocessTime,
                            detectionTime = detectionTime,
                            totalTime = totalTime,
                            liveness = displayedLiveness,
                            livenessTime = displayedLivenessTime
                        )

                        mainExecutor.execute {
                            if (!isDisposed) {
                                overlayState = newState
                                OsRuntime.metrics.markUiDispatch(
                                    frameId,
                                    (SystemClock.elapsedRealtimeNanos() -
                                            callbackStartNs) / 1_000_000f
                                )
                            }
                        }

                    } catch (e: Exception) {

                        Log.e(
                            "SCRFD",
                            "图像处理或模型推理失败",
                            e
                        )

                    } finally {
                        try {
                            imageProxy.close()
                        } finally {
                            gate.exit()
                        }
                    }
                }

                val cameraSelector =
                    CameraSelector.DEFAULT_FRONT_CAMERA

                provider.unbindAll()

                provider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview,
                    analysis
                )

                Log.d("SCRFD", "摄像头绑定成功")

            } catch (e: Exception) {

                Log.e(
                    "SCRFD",
                    "摄像头绑定失败",
                    e
                )
            }

        }, mainExecutor)

        onDispose {

            isDisposed = true

            imageAnalysis?.clearAnalyzer()

            if (cameraProviderFuture.isDone) {
                try {
                    cameraProviderFuture.get().unbindAll()
                } catch (e: Exception) {
                    Log.e(
                        "SCRFD",
                        "释放摄像头失败",
                        e
                    )
                }
            }

            analysisExecutor.shutdown()
        }
    }

    // 摄像头预览与检测结果
    Box(modifier = modifier.fillMaxSize()) {

        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        // 多张人脸提示：只取置信度最高的一张做活体与特征，需提醒保持单人
        if (overlayState.detections.size > 1) {

            Text(
                text = "检测到 ${overlayState.detections.size} 张人脸，请保持画面中只有一人",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .background(
                        Color(0xFFD84315).copy(alpha = 0.88f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        var showDetectionDetails by remember {
            mutableStateOf(false)
        }

        // 右上角检测详情
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
            horizontalAlignment = Alignment.End
        ) {

            TextButton(
                onClick = {
                    showDetectionDetails = !showDetectionDetails
                },
                modifier = Modifier.background(
                    Color.Black.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
            ) {

                Text(
                    text = if (showDetectionDetails) {
                        "收起详情 ▲"
                    } else {
                        "检测详情 ▼"
                    },
                    color = Color.White,
                    fontSize = 13.sp
                )
            }

            if (showDetectionDetails) {

                Column(
                    modifier = Modifier
                        .background(
                            Color.Black.copy(alpha = 0.75f),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(12.dp)
                ) {

                    Text(
                        text = "SCRFD 人脸检测",
                        color = Color.White,
                        fontSize = 14.sp
                    )

                    Text(
                        text = "预处理：${"%.2f".format(overlayState.preprocessTime)} ms",
                        color = Color.White,
                        fontSize = 12.sp
                    )

                    Text(
                        text = "模型检测：${"%.2f".format(overlayState.detectionTime)} ms",
                        color = Color.White,
                        fontSize = 12.sp
                    )

                    Text(
                        text = "总耗时：${"%.2f".format(overlayState.totalTime)} ms",
                        color = Color.Yellow,
                        fontSize = 12.sp
                    )

                    Text(
                        text = "检测到人脸：${overlayState.detections.size}",
                        color = Color.White,
                        fontSize = 12.sp
                    )

                    Text(
                        text = "活体检测耗时：${"%.2f".format(overlayState.livenessTime)} ms",
                        color = Color.White,
                        fontSize = 12.sp
                    )

                    val live = overlayState.liveness

                    Text(
                        text = when {
                            aiInference?.isReady() != true ->
                                "活体检测：模型未连接"

                            live == null ->
                                "活体检测：等待人脸"

                            !live.stable ->
                                "活体检测：正在分析 ${live.frameCount}/3"

                            live.isLive == true ->
                                "活体检测：真人"

                            else ->
                                "活体检测：疑似攻击"
                        },
                        color = when {
                            live?.stable == true && live.isLive == true ->
                                Color.Green

                            live?.stable == true && live.isLive == false ->
                                Color.Red

                            else ->
                                Color.Yellow
                        },
                        fontSize = 12.sp
                    )

                    if (live != null) {

                        Text(
                            text = "真人分数：${"%.1f".format(live.liveScore * 100)}%",
                            color = Color.White,
                            fontSize = 12.sp
                        )

                        Text(
                            text = "攻击风险：${"%.1f".format(live.attackScore * 100)}%",
                            color = Color.White,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // 活体检测状态显示
        val live = overlayState.liveness

        if (overlayState.detections.isNotEmpty()) {

            val statusText = when {
                aiInference?.isReady() != true ->
                    "活体模型未连接"

                live == null ->
                    "正在进行活体检测…"

                !live.stable ->
                    "活体分析中 ${live.frameCount}/3"

                live.isLive == true ->
                    "真人"

                else ->
                    "疑似攻击"
            }

            val statusColor = when {
                live?.stable == true && live.isLive == true ->
                    Color(0xFF00C853)

                live?.stable == true && live.isLive == false ->
                    Color.Red

                else ->
                    Color.Yellow
            }

            Text(
                text = statusText,
                color = statusColor,
                fontSize = 18.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp)
                    .background(
                        Color.Black.copy(alpha = 0.7f),
                        RoundedCornerShape(10.dp)
                    )
                    .padding(
                        horizontal = 20.dp,
                        vertical = 10.dp
                    )
            )
        }

        // 人脸框、关键点、置信度
        Canvas(
            modifier = Modifier.fillMaxSize()
        ) {

            val state = overlayState

            if (state.detections.isEmpty()) {
                return@Canvas
            }

            val displayScale = maxOf(
                size.width / state.imageWidth.toFloat(),
                size.height / state.imageHeight.toFloat()
            )

            val offsetX =
                (size.width - state.imageWidth * displayScale) / 2f

            val offsetY =
                (size.height - state.imageHeight * displayScale) / 2f

            val textPaint = Paint().apply {

                color = android.graphics.Color.GREEN
                textSize = 36f

                typeface = Typeface.create(
                    Typeface.DEFAULT,
                    Typeface.BOLD
                )

                isAntiAlias = true
            }

            drawIntoCanvas { canvas ->

                val nativeCanvas = canvas.nativeCanvas

                for (face in state.detections) {

                    val left =
                        (face.x1 - state.padX) / state.scale

                    val top =
                        (face.y1 - state.padY) / state.scale

                    val right =
                        (face.x2 - state.padX) / state.scale

                    val bottom =
                        (face.y2 - state.padY) / state.scale

                    // 前置摄像头镜像
                    val screenLeft =
                        size.width -
                                (offsetX + right * displayScale)

                    val screenRight =
                        size.width -
                                (offsetX + left * displayScale)

                    val screenTop =
                        offsetY + top * displayScale

                    val screenBottom =
                        offsetY + bottom * displayScale

                    drawRect(
                        color = Color.Green,
                        topLeft = Offset(
                            screenLeft,
                            screenTop
                        ),
                        size = androidx.compose.ui.geometry.Size(
                            screenRight - screenLeft,
                            screenBottom - screenTop
                        ),
                        style = Stroke(width = 4f)
                    )

                    val confidenceText =
                        "Face: ${"%.2f".format(face.confidence)}"

                    nativeCanvas.drawText(
                        confidenceText,
                        screenLeft.coerceAtLeast(0f),
                        (screenTop - 10f).coerceAtLeast(36f),
                        textPaint
                    )

                    // 五个人脸关键点
                    for (point in face.keypoints) {

                        val pointX =
                            (point.first - state.padX) / state.scale

                        val pointY =
                            (point.second - state.padY) / state.scale

                        val screenX =
                            size.width -
                                    (offsetX + pointX * displayScale)

                        val screenY =
                            offsetY + pointY * displayScale

                        drawCircle(
                            color = Color.Red,
                            radius = 5f,
                            center = Offset(
                                screenX,
                                screenY
                            )
                        )
                    }
                }
            }
        }
    }
}
