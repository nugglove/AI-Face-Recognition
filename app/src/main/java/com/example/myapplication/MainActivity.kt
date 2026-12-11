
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

    val context = androidx.compose.ui.platform.LocalContext.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var isCameraStarted by remember {
        mutableStateOf(false)
    }

    // 模型加载状态
    var modelStatus by remember {
        mutableStateOf("模型状态：尚未加载")
    }

    // 保存模型对象
    var scrfdModel by remember {
        mutableStateOf<ScrfdModel?>(null)
    }

    // 协程
    val scope = rememberCoroutineScope()

    // 加载状态
    var isLoading by remember {
        mutableStateOf(false)
    }

    // 页面退出时释放模型
    DisposableEffect(scrfdModel) {
        onDispose {
            scrfdModel?.close()
        }
    }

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

        if (isCameraStarted && hasCameraPermission) {
            CameraPreview(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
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
                            val loadedModel = withContext(Dispatchers.IO) {
                                ScrfdModel(context)
                            }

                            scrfdModel = loadedModel

                            modelStatus =
                                "模型加载成功！\n" +
                                        "输入节点：${loadedModel.getInputNames()}\n" +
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
                if (isLoading) "正在加载..." else "加载 SCRFD 模型"
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = modelStatus,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
