
package com.example.myapplication

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import com.example.myapplication.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MyApplicationTheme {
                FaceRecognitionPage()
            }
        }
    }
}

@Composable
fun FaceRecognitionPage() {

    val context = LocalContext.current

    // 检查摄像头权限
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    // 摄像头启动状态
    var isCameraStarted by remember {
        mutableStateOf(false)
    }

    // 模型加载状态
    var modelStatus by remember {
        mutableStateOf("模型状态：尚未加载")
    }

    // 保存 SCRFD 模型对象
    var scrfdModel by remember {
        mutableStateOf<ScrfdModel?>(null)
    }

    // 协程作用域
    val scope = rememberCoroutineScope()

    // 模型加载中状态
    var isLoading by remember {
        mutableStateOf(false)
    }

    // 始终获取最新的模型对象
    val currentScrfdModel = rememberUpdatedState(scrfdModel)

    // 页面退出时释放模型
    DisposableEffect(Unit) {
        onDispose {
            currentScrfdModel.value?.close()
        }
    }

    // 摄像头权限申请
    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission()
        ) { granted ->
            hasCameraPermission = granted
            isCameraStarted = granted
        }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {

        Text(
            text = "AI 人脸识别系统",
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = if (isCameraStarted) {
                "摄像头状态：运行中"
            } else {
                "摄像头状态：未启动"
            }
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 显示摄像头预览
        if (isCameraStarted && hasCameraPermission) {

            CameraPreview(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                scrfdModel = scrfdModel
            )

        } else {

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("点击下方按钮启动前置摄像头")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 启动摄像头
        Button(
            onClick = {
                if (hasCameraPermission) {
                    isCameraStarted = true
                } else {
                    permissionLauncher.launch(
                        Manifest.permission.CAMERA
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("启动人脸识别")
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 关闭摄像头
        Button(
            onClick = {
                isCameraStarted = false
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("关闭摄像头")
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 加载 SCRFD 模型
        Button(
            onClick = {

                if (!isLoading && scrfdModel == null) {

                    isLoading = true
                    modelStatus = "正在加载 SCRFD 模型..."

                    scope.launch {

                        try {

                            // 在 IO 线程加载模型
                            val loadedModel = withContext(Dispatchers.IO) {
                                ScrfdModel(context)
                            }

                            scrfdModel = loadedModel

                            // 显示模型信息
                            modelStatus =
                                "模型加载成功！\n" +
                                        "输入节点：${loadedModel.getInputNames()}\n" +
                                        "输入形状：${loadedModel.getInputShape().contentToString()}\n" +
                                        "输入类型：${loadedModel.getInputType()}\n" +
                                        "输出节点：${loadedModel.getOutputNames()}"

                        } catch (e: Exception) {

                            modelStatus =
                                "模型加载失败：${e.message}"

                        } finally {

                            isLoading = false
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !isLoading && scrfdModel == null
        ) {
            Text(
                if (isLoading) {
                    "正在加载..."
                } else {
                    "加载 SCRFD 模型"
                }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 显示模型状态
        Text(
            text = modelStatus,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
