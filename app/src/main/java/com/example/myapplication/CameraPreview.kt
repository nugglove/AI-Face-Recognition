
package com.example.myapplication

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

// 保存摄像头画面上的人脸检测数据
private data class FaceOverlayState(
    val detections: List<FaceDetection> = emptyList(),
    val scale: Float = 1f,
    val padX: Int = 0,
    val padY: Int = 0,
    val imageWidth: Int = 640,
    val imageHeight: Int = 480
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

    // 保存当前人脸检测结果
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

    // 摄像头和模型发生变化时，重新绑定分析流程
    DisposableEffect(lifecycleOwner, previewView, scrfdModel) {

        // 每次创建新的分析线程
        val analysisExecutor = Executors.newSingleThreadExecutor()

        val cameraProviderFuture =
            ProcessCameraProvider.getInstance(context)

        var imageAnalysis: ImageAnalysis? = null
        var isDisposed = false

        // 模型尚未加载时清空检测框
        if (scrfdModel == null) {
            overlayState = FaceOverlayState()
        }

        cameraProviderFuture.addListener({

            // 如果页面已经退出，就不再绑定摄像头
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
                    // 将摄像头图像转换成模型输入数据
                    val result = preprocessor.preprocess(imageProxy)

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

                    // 执行 SCRFD 模型推理
                    val detections = scrfdModel?.detect(
                        result.inputData
                    ) ?: emptyList()

                    // 更新界面上的人脸检测结果
                    overlayState = FaceOverlayState(
                        detections = detections,
                        scale = result.scale,
                        padX = result.padX,
                        padY = result.padY,
                        imageWidth = rotatedWidth,
                        imageHeight = rotatedHeight
                    )

                } catch (e: Exception) {
                    Log.e(
                        "SCRFD",
                        "图像处理或模型推理失败",
                        e
                    )
                } finally {
                    // 无论处理成功还是失败，都必须释放图像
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

        }, ContextCompat.getMainExecutor(context))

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

    // 显示摄像头画面和人脸检测框
    Box(modifier = modifier.fillMaxSize()) {

        // 摄像头预览
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        // 绘制人脸边界框和五官关键点
        Canvas(
            modifier = Modifier.fillMaxSize()
        ) {

            val state = overlayState

            if (state.detections.isEmpty()) {
                return@Canvas
            }

            // 计算 PreviewView 的 FILL_CENTER 缩放比例
            val displayScale = maxOf(
                size.width / state.imageWidth.toFloat(),
                size.height / state.imageHeight.toFloat()
            )

            // 计算居中裁剪偏移量
            val offsetX =
                (size.width -
                        state.imageWidth * displayScale) / 2f

            val offsetY =
                (size.height -
                        state.imageHeight * displayScale) / 2f

            // 遍历检测到的所有人脸
            for (face in state.detections) {

                // 将模型输入坐标还原到旋转后的原图坐标
                val left =
                    (face.x1 - state.padX) / state.scale

                val top =
                    (face.y1 - state.padY) / state.scale

                val right =
                    (face.x2 - state.padX) / state.scale

                val bottom =
                    (face.y2 - state.padY) / state.scale

                // 映射到屏幕显示坐标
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

                // 绘制人脸边界框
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

                    // 绘制关键点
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
