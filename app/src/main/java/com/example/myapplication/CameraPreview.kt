
package com.example.myapplication

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Paint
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

// 保存摄像头画面上的人脸检测数据和耗时
private data class FaceOverlayState(
    val detections: List<FaceDetection> = emptyList(),
    val scale: Float = 1f,
    val padX: Int = 0,
    val padY: Int = 0,
    val imageWidth: Int = 640,
    val imageHeight: Int = 480,
    val preprocessTime: Float = 0f,
    val detectionTime: Float = 0f,
    val totalTime: Float = 0f
)

@Composable
fun CameraPreview(
    modifier: Modifier = Modifier,
    scrfdModel: ScrfdModel? = null
) {
    val context = LocalContext.current

    // 检查摄像头权限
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

    // 保存当前检测结果
    var overlayState by remember {
        mutableStateOf(FaceOverlayState())
    }

    // 创建摄像头预览控件
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode =
                PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    // 创建图像预处理器
    val preprocessor = remember {
        ImagePreprocessor()
    }

    // 摄像头和模型变化时重新绑定分析流程
    DisposableEffect(lifecycleOwner, previewView, scrfdModel) {

        val analysisExecutor = Executors.newSingleThreadExecutor()

        val mainExecutor = ContextCompat.getMainExecutor(context)

        val cameraProviderFuture =
            ProcessCameraProvider.getInstance(context)

        var imageAnalysis: ImageAnalysis? = null
        var isDisposed = false

        if (scrfdModel == null) {
            overlayState = FaceOverlayState()
        }

        cameraProviderFuture.addListener({

            if (isDisposed) {
                return@addListener
            }

            val cameraProvider = cameraProviderFuture.get()

            // 创建摄像头预览
            val preview = Preview.Builder().build()
            preview.surfaceProvider = previewView.surfaceProvider

            // 创建图像分析器
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(
                    ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                )
                .build()

            imageAnalysis = analysis

            // 设置图像分析回调
            analysis.setAnalyzer(analysisExecutor) { imageProxy ->

                try {
                    // 记录整个检测流程开始时间
                    val totalStart =
                        SystemClock.elapsedRealtimeNanos()

                    // 获取旋转后的图像尺寸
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

                    // 记录预处理开始时间
                    val preprocessStart =
                        SystemClock.elapsedRealtimeNanos()

                    // 将摄像头图像转换为模型输入数据
                    val result = preprocessor.preprocess(imageProxy)

                    // 计算预处理耗时
                    val preprocessEnd =
                        SystemClock.elapsedRealtimeNanos()

                    val preprocessTime =
                        (preprocessEnd - preprocessStart) / 1_000_000f

                    // 记录模型检测开始时间
                    val detectionStart =
                        SystemClock.elapsedRealtimeNanos()

                    // 执行 SCRFD 模型推理和结果解码
                    val detections = scrfdModel?.detect(
                        result.inputData
                    ) ?: emptyList()

                    // 计算模型检测耗时
                    val detectionEnd =
                        SystemClock.elapsedRealtimeNanos()

                    val detectionTime =
                        (detectionEnd - detectionStart) / 1_000_000f

                    // 计算整个流程耗时
                    val totalEnd =
                        SystemClock.elapsedRealtimeNanos()

                    val totalTime =
                        (totalEnd - totalStart) / 1_000_000f

                    // 创建本次检测结果
                    val newState = FaceOverlayState(
                        detections = detections,
                        scale = result.scale,
                        padX = result.padX,
                        padY = result.padY,
                        imageWidth = rotatedWidth,
                        imageHeight = rotatedHeight,
                        preprocessTime = preprocessTime,
                        detectionTime = detectionTime,
                        totalTime = totalTime
                    )

                    // 在主线程更新界面
                    mainExecutor.execute {
                        if (!isDisposed) {
                            overlayState = newState
                        }
                    }

                } catch (e: Exception) {
                    Log.e(
                        "SCRFD",
                        "图像处理或模型推理失败",
                        e
                    )
                } finally {
                    // 释放摄像头图像
                    imageProxy.close()
                }
            }

            // 使用前置摄像头
            val cameraSelector =
                CameraSelector.DEFAULT_FRONT_CAMERA

            try {
                cameraProvider.unbindAll()

                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview,
                    analysis
                )

                Log.d("SCRFD", "摄像头绑定成功")

            } catch (e: Exception) {
                Log.e("SCRFD", "摄像头绑定失败", e)
            }

        }, mainExecutor)

        // 页面退出或模型变化时释放资源
        onDispose {
            isDisposed = true

            imageAnalysis?.clearAnalyzer()

            if (cameraProviderFuture.isDone) {
                try {
                    cameraProviderFuture.get().unbindAll()
                } catch (e: Exception) {
                    Log.e("SCRFD", "释放摄像头失败", e)
                }
            }

            analysisExecutor.shutdown()
        }
    }

    // 显示摄像头画面和检测结果
    Box(modifier = modifier.fillMaxSize()) {

        // 摄像头预览
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )


// 控制检测详情面板的展开状态
        var showDetectionDetails by remember {
            mutableStateOf(false)
        }

// 右上角检测详情按钮和面板
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
            horizontalAlignment = Alignment.End
        ) {

            // 检测详情按钮
            androidx.compose.material3.TextButton(
                onClick = {
                    showDetectionDetails = !showDetectionDetails
                },
                modifier = Modifier
                    .background(
                        Color.Black.copy(alpha = 0.65f),
                        RoundedCornerShape(8.dp)
                    )
            ) {
                Text(
                    text = if (showDetectionDetails) "收起详情 ▲" else "检测详情 ▼",
                    color = Color.White,
                    fontSize = 13.sp
                )
            }

            // 展开后显示检测数据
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
                }
            }
        }


        // 绘制人脸框、关键点和置信度
        Canvas(
            modifier = Modifier.fillMaxSize()
        ) {

            val state = overlayState

            if (state.detections.isEmpty()) {
                return@Canvas
            }

            // 计算预览画面的缩放比例
            val displayScale = maxOf(
                size.width / state.imageWidth.toFloat(),
                size.height / state.imageHeight.toFloat()
            )

            // 计算居中裁剪偏移
            val offsetX =
                (size.width -
                        state.imageWidth * displayScale) / 2f

            val offsetY =
                (size.height -
                        state.imageHeight * displayScale) / 2f

            // 绘制文字使用的画笔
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

                // 遍历检测到的人脸
                for (face in state.detections) {

                    // 将模型坐标还原到原图坐标
                    val left =
                        (face.x1 - state.padX) / state.scale

                    val top =
                        (face.y1 - state.padY) / state.scale

                    val right =
                        (face.x2 - state.padX) / state.scale

                    val bottom =
                        (face.y2 - state.padY) / state.scale

                    // 映射到屏幕坐标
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

                    // 绘制绿色人脸框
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

                    // 显示人脸置信度
                    val confidenceText =
                        "Face: ${"%.2f".format(face.confidence)}"

                    nativeCanvas.drawText(
                        confidenceText,
                        screenLeft.coerceAtLeast(0f),
                        (screenTop - 10f).coerceAtLeast(36f),
                        textPaint
                    )

                    // 绘制五个人脸关键点
                    for (point in face.keypoints) {

                        // 还原关键点坐标
                        val pointX =
                            (point.first - state.padX) / state.scale

                        val pointY =
                            (point.second - state.padY) / state.scale

                        // 映射到屏幕坐标
                        val screenX =
                            size.width -
                                    (offsetX + pointX * displayScale)

                        val screenY =
                            offsetY + pointY * displayScale

                        // 绘制红色关键点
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
