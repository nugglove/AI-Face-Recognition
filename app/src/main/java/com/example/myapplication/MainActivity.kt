
package com.example.myapplication

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.core.content.ContextCompat
import com.example.myapplication.ai.AiInference
import com.example.myapplication.ai.AiServiceClient
import com.example.myapplication.ai.LocalAiInference
import com.example.myapplication.ai.RemoteAiInference
import com.example.myapplication.debug.OsDebugPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.myapplication.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Log.e("APP_TEST", "我的 App 已经成功运行！")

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
    val scope = rememberCoroutineScope()

    // ==============================
    // 数据库状态
    // ==============================

    var databaseReady by remember {
        mutableStateOf(false)
    }

    var databaseStatus by remember {
        mutableStateOf("正在加载人脸数据库...")
    }

    var registeredNames by remember {
        mutableStateOf<List<String>>(emptyList())
    }

    val registeredCount = registeredNames.size

    LaunchedEffect(Unit) {

        val result = withContext(Dispatchers.IO) {
            FaceDatabase.initialize(context)
        }

        databaseReady = result.success
        databaseStatus = result.message

        if (result.success) {
            registeredNames = FaceDatabase.getAllNames()
        }

        Log.d("FaceDatabase", result.message)
    }

    fun refreshDatabaseState() {
        registeredNames = FaceDatabase.getAllNames()
    }

    // ==============================
    // 摄像头权限
    // ==============================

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

    // ==============================
    // SCRFD 模型
    // ==============================

    var scrfdModel by remember {
        mutableStateOf<ScrfdModel?>(null)
    }

    var modelStatus by remember {
        mutableStateOf("SCRFD：尚未加载")
    }

    var isLoading by remember {
        mutableStateOf(false)
    }

    // ==============================
    // EdgeFace 模型
    // ==============================

    var edgeFaceModel by remember {
        mutableStateOf<EdgeFaceModel?>(null)
    }

    var edgeFaceStatus by remember {
        mutableStateOf("EdgeFace：尚未加载")
    }

    var isEdgeFaceLoading by remember {
        mutableStateOf(false)
    }

    // ==============================
    // MiniFASNetV2 活体模型
    // ==============================

    var miniFASNetModel by remember {
        mutableStateOf<MiniFASNetModel?>(null)
    }

    var miniFASNetStatus by remember {
        mutableStateOf("MiniFASNetV2：尚未加载")
    }

    var isMiniFASNetLoading by remember {
        mutableStateOf(false)
    }

    // ==============================
    // 三个模型的加载逻辑
    // 进入页面自动加载，同时供"重新加载"按钮复用
    // ==============================

    suspend fun loadScrfdModel() {

        if (isLoading || scrfdModel != null) return

        isLoading = true
        modelStatus = "正在加载 SCRFD 模型…"

        try {

            val loaded = withContext(Dispatchers.IO) {
                ScrfdModel(context)
            }

            scrfdModel?.close()
            scrfdModel = loaded
            modelStatus = "SCRFD 人脸检测已就绪"

        } catch (e: Exception) {

            modelStatus = "SCRFD 加载失败：${e.message}"

            Log.e("SCRFD", "模型加载失败", e)

        } finally {
            isLoading = false
        }
    }

    suspend fun loadEdgeFaceModel() {

        if (isEdgeFaceLoading || edgeFaceModel != null) return

        isEdgeFaceLoading = true
        edgeFaceStatus = "正在加载 EdgeFace 模型…"

        try {

            val loaded = withContext(Dispatchers.IO) {
                EdgeFaceModel(context)
            }

            edgeFaceModel?.close()
            edgeFaceModel = loaded
            edgeFaceStatus = "EdgeFace 特征提取已就绪"

        } catch (e: Exception) {

            edgeFaceStatus = "EdgeFace 加载失败：${e.message}"

            Log.e("EdgeFace", "模型加载失败", e)

        } finally {
            isEdgeFaceLoading = false
        }
    }

    suspend fun loadMiniFASNetModel() {

        if (isMiniFASNetLoading || miniFASNetModel != null) return

        isMiniFASNetLoading = true
        miniFASNetStatus = "正在加载 MiniFASNetV2 模型…"

        try {

            val loaded = withContext(Dispatchers.IO) {
                MiniFASNetModel(context)
            }

            miniFASNetModel?.close()
            miniFASNetModel = loaded
            miniFASNetStatus = "MiniFASNetV2 活体检测已就绪"

            Log.d("MiniFASNet", "活体检测模型加载成功")

        } catch (e: Exception) {

            miniFASNetStatus = "MiniFASNetV2 加载失败：${e.message}"

            Log.e("MiniFASNet", "模型加载失败", e)

        } finally {
            isMiniFASNetLoading = false
        }
    }

    // ==============================
    // 运行架构：单进程 / 双进程（Binder IPC）
    // ==============================

    // 默认双进程：摄像头与 SCRFD 在主进程，活体与特征提取在 :ai 进程
    var useAiProcess by remember {
        mutableStateOf(true)
    }

    val aiClient = remember {
        AiServiceClient(context.applicationContext)
    }

    var aiSnapshot by remember {
        mutableStateOf(aiClient.snapshot())
    }

    // 单进程实现用 lambda 取模型，异步加载完成后自动生效
    val localInference = remember {
        LocalAiInference(
            livenessProvider = { miniFASNetModel },
            featureProvider = { edgeFaceModel }
        )
    }

    val remoteInference = remember {
        RemoteAiInference(aiClient)
    }

    val aiInference: AiInference =
        if (useAiProcess) remoteInference else localInference

    LaunchedEffect(useAiProcess) {
        if (useAiProcess) aiClient.start() else aiClient.stop()
    }

    DisposableEffect(Unit) {
        onDispose { aiClient.stop() }
    }

    // 调试面板轮询：连接状态、请求统计、两个进程的 PSS
    LaunchedEffect(useAiProcess) {

        while (isActive) {

            aiSnapshot = withContext(Dispatchers.IO) {
                aiClient.snapshot(includeMemory = useAiProcess)
            }

            delay(500L)
        }
    }

    val remoteReady = aiSnapshot.modelsReady

    val edgeFaceReady =
        if (useAiProcess) remoteReady else edgeFaceModel != null

    val livenessReady =
        if (useAiProcess) remoteReady else miniFASNetModel != null

    val loadedCount =
        listOf(scrfdModel != null, edgeFaceReady, livenessReady).count { it }

    // 双进程模式下，这两个模型的状态由推理服务进程决定
    val displayEdgeFaceStatus = if (useAiProcess) {
        when {
            remoteReady -> "EdgeFace 特征提取已就绪（推理服务进程）"
            aiSnapshot.state == AiServiceClient.ConnectionState.CONNECTED ->
                "推理服务进程正在加载模型…"
            aiSnapshot.state == AiServiceClient.ConnectionState.DISCONNECTED ->
                "推理服务已断开，正在重连…"
            else -> "等待推理服务进程…"
        }
    } else {
        edgeFaceStatus
    }

    val displayMiniFASNetStatus = if (useAiProcess) {
        when {
            remoteReady -> "MiniFASNetV2 活体检测已就绪（推理服务进程）"
            aiSnapshot.state == AiServiceClient.ConnectionState.CONNECTED ->
                "推理服务进程正在加载模型…"
            aiSnapshot.state == AiServiceClient.ConnectionState.DISCONNECTED ->
                "推理服务已断开，正在重连…"
            else -> "等待推理服务进程…"
        }
    } else {
        miniFASNetStatus
    }

    // 进入页面即自动加载：SCRFD 始终在本进程；
    // 双进程模式下另外两个模型由 :ai 进程负责，不在主进程重复加载
    LaunchedEffect(useAiProcess) {

        loadScrfdModel()

        if (useAiProcess) {

            // 从单进程切回双进程：释放主进程里多余的模型，
            // 否则两个进程会各持一份 ORT session，内存直接翻倍
            if (edgeFaceModel != null) {
                edgeFaceModel?.close()
                edgeFaceModel = null
                edgeFaceStatus = "由推理服务进程提供"
            }

            if (miniFASNetModel != null) {
                miniFASNetModel?.close()
                miniFASNetModel = null
                miniFASNetStatus = "由推理服务进程提供"
            }

        } else {
            loadEdgeFaceModel()
            loadMiniFASNetModel()
        }
    }

    // ==============================
    // 当前人脸特征与活体状态
    // ==============================

    var latestFaceFeature by remember {
        mutableStateOf<FloatArray?>(null)
    }

    var latestFeatureTime by remember {
        mutableLongStateOf(0L)
    }

    var isLiveVerified by remember {
        mutableStateOf(false)
    }

    var latestLiveTime by remember {
        mutableLongStateOf(0L)
    }

    var livenessMessage by remember {
        mutableStateOf("等待活体检测")
    }

    // 接收 CameraPreview 发出的活体状态
    val currentLiveCallback = rememberUpdatedState<(StableLivenessResult?) -> Unit>(
        { result ->

            if (result == null) {

                isLiveVerified = false
                latestLiveTime = 0L
                latestFaceFeature = null
                latestFeatureTime = 0L
                livenessMessage = "未检测到人脸"

            } else {

                latestLiveTime = SystemClock.elapsedRealtime()

                if (!result.stable) {

                    isLiveVerified = false
                    latestFaceFeature = null
                    latestFeatureTime = 0L

                    livenessMessage =
                        "活体分析中：${result.frameCount}/3"

                } else if (result.isLive == true) {

                    isLiveVerified = true

                    livenessMessage =
                        "活体检测通过，真人分数：${"%.1f".format(result.liveScore * 100)}%"

                } else {

                    isLiveVerified = false
                    latestFaceFeature = null
                    latestFeatureTime = 0L

                    livenessMessage =
                        "活体检测未通过，疑似攻击"
                }
            }
        }
    )

    // 当前人脸必须同时满足：
    // 1. 摄像头开启
    // 2. 活体检测通过
    // 3. 活体结果未过期
    // 4. 特征提取结果未过期
    fun getCurrentFaceFeature(): FloatArray? {

        if (!isCameraStarted || !hasCameraPermission) {
            return null
        }

        if (!isLiveVerified) {
            return null
        }

        val now = SystemClock.elapsedRealtime()

        if (now - latestLiveTime > 1500L) {
            return null
        }

        if (now - latestFeatureTime > 2500L) {
            return null
        }

        return latestFaceFeature?.copyOf()
    }

    // ==============================
    // 注册状态
    // ==============================

    var personName by remember {
        mutableStateOf("")
    }

    var consentGiven by remember {
        mutableStateOf(false)
    }

    var registerStatus by remember {
        mutableStateOf("等待人脸特征")
    }

    var isRegistering by remember {
        mutableStateOf(false)
    }

    // ==============================
    // 识别状态
    // ==============================

    var identifyResult by remember {
        mutableStateOf<FaceRecognitionResult?>(null)
    }

    var identifyMessage by remember {
        mutableStateOf("等待识别")
    }

    var isRecognizing by remember {
        mutableStateOf(false)
    }

    // ==============================
    // 模块窗口状态
    // ==============================

    var showRegisterDialog by remember {
        mutableStateOf(false)
    }

    var showIdentifyDialog by remember {
        mutableStateOf(false)
    }

    var showModelDialog by remember {
        mutableStateOf(false)
    }

    var showTemplateDialog by remember {
        mutableStateOf(false)
    }

    var pendingDeleteName by remember {
        mutableStateOf<String?>(null)
    }

    var isDeleting by remember {
        mutableStateOf(false)
    }

    // ==============================
    // 模型生命周期
    // ==============================

    val currentScrfdModel = rememberUpdatedState(scrfdModel)
    val currentEdgeFaceModel = rememberUpdatedState(edgeFaceModel)
    val currentMiniFASNetModel = rememberUpdatedState(miniFASNetModel)

    DisposableEffect(Unit) {

        onDispose {

            currentScrfdModel.value?.close()
            currentEdgeFaceModel.value?.close()
            currentMiniFASNetModel.value?.close()

            Log.d(
                "ModelManager",
                "所有 ONNX 模型资源已释放"
            )
        }
    }

    // ==============================
    // 摄像头权限申请
    // ==============================

    // 权限被"拒绝且不再询问"后，只能引导用户去系统设置开启
    var permissionDeniedForever by remember {
        mutableStateOf(false)
    }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission()
        ) { granted ->

            hasCameraPermission = granted
            isCameraStarted = granted

            if (granted) {

                permissionDeniedForever = false

            } else {

                // 系统不再弹窗 = 用户勾选了"不再询问"，或已被判定为永久拒绝
                val canAskAgain =
                    (context as? ComponentActivity)
                        ?.shouldShowRequestPermissionRationale(
                            Manifest.permission.CAMERA
                        ) ?: true

                permissionDeniedForever = !canAskAgain

                Log.e(
                    "Camera",
                    "用户未授予摄像头权限，可再次申请：$canAskAgain"
                )
            }
        }

    // 从系统设置返回时，重新读取一次权限状态
    DisposableEffect(context) {

        val lifecycleOwner = context as? LifecycleOwner

        val observer = LifecycleEventObserver { _, event ->

            if (event == Lifecycle.Event.ON_RESUME) {

                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED

                if (granted) {
                    hasCameraPermission = true
                    permissionDeniedForever = false
                } else {
                    hasCameraPermission = false
                }
            }
        }

        lifecycleOwner?.lifecycle?.addObserver(observer)

        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
        }
    }

    fun openAppSettings() {

        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e("Camera", "无法打开应用设置页", e)
        }
    }

    fun requestCameraPermission() {

        if (permissionDeniedForever) {
            openAppSettings()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // ==============================
    // 执行身份识别
    // ==============================

    fun performRecognition() {

        val feature = getCurrentFaceFeature()

        if (feature == null) {

            identifyResult = null

            identifyMessage = when {
                !isCameraStarted ->
                    "请先启动摄像头"

                !isLiveVerified ->
                    "活体检测尚未通过，拒绝识别"

                else ->
                    "当前人脸特征已过期，请重新面对摄像头"
            }

            return
        }

        if (!databaseReady) {

            identifyResult = null
            identifyMessage = "人脸数据库尚未准备好"

            return
        }

        if (registeredCount == 0) {

            identifyResult = null
            identifyMessage = "暂无注册人员，请先注册"

            return
        }

        isRecognizing = true
        identifyMessage = "正在识别..."

        scope.launch {

            try {

                val result = withContext(Dispatchers.Default) {
                    FaceDatabase.recognize(feature)
                }

                // 防止识别过程中活体状态已经失效
                if (getCurrentFaceFeature() == null) {

                    identifyResult = null
                    identifyMessage =
                        "识别期间活体状态失效，已拒绝本次识别"

                } else {

                    identifyResult = result

                    identifyMessage = when {

                        result == null ->
                            "识别失败，请检查人脸特征"

                        result.isKnown ->
                            "识别成功：${result.name}"

                        else ->
                            "未知身份：拒绝通过"
                    }
                }

            } catch (e: Exception) {

                identifyResult = null
                identifyMessage = "识别异常：${e.message}"

                Log.e(
                    "FaceRecognition",
                    "识别失败",
                    e
                )

            } finally {
                isRecognizing = false
            }
        }
    }

    // ==============================
    // 主界面
    // ==============================

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Column(modifier = Modifier.weight(1f)) {

                Text(
                    text = "AI 人脸识别系统",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = "端侧离线推理 · 人脸检测 / 活体防伪 / 身份识别",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            StatusPill(
                text = if (isCameraStarted) "运行中" else "待机",
                positive = isCameraStarted
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            SummaryTile(
                modifier = Modifier.weight(1f),
                label = "摄像头",
                value = if (isCameraStarted) "运行中" else "未启动"
            )

            SummaryTile(
                modifier = Modifier.weight(1f),
                label = "活体检测",
                value = when {
                    isLiveVerified -> "已通过"
                    !isCameraStarted -> "待机"
                    else -> "分析中"
                }
            )

            SummaryTile(
                modifier = Modifier.weight(1f),
                label = "人脸模板",
                value = "$registeredCount 人"
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ==============================
        // 模块一：人脸采集与检测
        // ==============================

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp)
        ) {

            Column(
                modifier = Modifier.padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {

                    Text(
                        text = "01",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    Text(
                        text = "人脸采集与检测",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (isCameraStarted && hasCameraPermission) {

                    CameraPreview(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .clip(RoundedCornerShape(16.dp)),

                        scrfdModel = scrfdModel,

                        aiInference = aiInference,

                        onFaceFeatureExtracted = { feature ->

                            latestFaceFeature = feature.copyOf()

                            latestFeatureTime =
                                SystemClock.elapsedRealtime()
                        },

                        onFaceLost = {

                            latestFaceFeature = null
                            latestFeatureTime = 0L

                            isLiveVerified = false
                            latestLiveTime = 0L

                            livenessMessage = "未检测到人脸"
                        },

                        onLivenessChanged = { result ->

                            currentLiveCallback.value(result)
                        }
                    )

                } else {

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {

                        if (!hasCameraPermission) {

                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {

                                Text(
                                    text = "需要摄像头权限",
                                    style = MaterialTheme.typography.titleMedium
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                Text(
                                    text = if (permissionDeniedForever) {
                                        "摄像头权限已被拒绝。请前往“设置 → 应用 → 应用管理 → 本应用 → 权限”开启摄像头，返回后会自动刷新状态。"
                                    } else {
                                        "开启权限后即可进行人脸采集与活体检测。所有数据只在本机处理。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(16.dp))

                                Button(
                                    onClick = { requestCameraPermission() }
                                ) {
                                    Text(
                                        if (permissionDeniedForever) {
                                            "去系统设置开启"
                                        } else {
                                            "授予摄像头权限"
                                        }
                                    )
                                }
                            }

                        } else {

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {

                                Text(
                                    text = "摄像头未启动",
                                    style = MaterialTheme.typography.titleMedium
                                )

                                Spacer(modifier = Modifier.height(6.dp))

                                Text(
                                    text = "点击下方按钮开启前置摄像头",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = livenessMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isLiveVerified) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {

                    Button(
                        onClick = {

                            if (hasCameraPermission) {
                                isCameraStarted = true
                            } else {
                                requestCameraPermission()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        enabled = !isCameraStarted
                    ) {
                        Text("启动摄像头")
                    }

                    OutlinedButton(
                        onClick = {

                            isCameraStarted = false

                            latestFaceFeature = null
                            latestFeatureTime = 0L

                            isLiveVerified = false
                            latestLiveTime = 0L

                            livenessMessage = "摄像头已关闭"

                            identifyResult = null
                            identifyMessage = "摄像头已关闭"

                            registerStatus = "摄像头已关闭"

                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        enabled = isCameraStarted
                    ) {
                        Text("关闭摄像头")
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ==============================
        // 模块二：人脸注册 / 模块三：身份识别
        // ==============================

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            Button(
                onClick = {

                    personName = ""
                    consentGiven = false
                    isRegistering = false

                    registerStatus =
                        if (getCurrentFaceFeature() != null) {
                            "活体检测通过，已获取当前人脸特征"
                        } else {
                            "请先启动摄像头并通过活体检测"
                        }

                    showRegisterDialog = true
                },
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp),
                enabled = databaseReady
            ) {
                Text(
                    text = "02  人脸注册",
                    style = MaterialTheme.typography.titleSmall
                )
            }

            Button(
                onClick = {

                    showIdentifyDialog = true
                    performRecognition()
                },
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp),
                enabled = databaseReady
            ) {
                Text(
                    text = "03  身份识别",
                    style = MaterialTheme.typography.titleSmall
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // ==============================
        // 模块四：模板管理 / 模型管理
        // ==============================

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            OutlinedButton(
                onClick = {
                    refreshDatabaseState()
                    showTemplateDialog = true
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(16.dp),
                enabled = databaseReady
            ) {
                Text("04  模板管理")
            }

            OutlinedButton(
                onClick = {
                    showModelDialog = true
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("模型管理")
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ==============================
        // 模型状态（自动加载结果）
        // ==============================

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp)
        ) {

            Column(modifier = Modifier.padding(14.dp)) {

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {

                    Text(
                        text = "模型状态",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )

                    Text(
                        text = "${loadedCount}/3 就绪",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                ModelStatusRow(
                    name = "SCRFD 人脸检测",
                    ready = scrfdModel != null,
                    status = modelStatus
                )

                ModelStatusRow(
                    name = "EdgeFace 特征提取",
                    ready = edgeFaceReady,
                    status = displayEdgeFaceStatus
                )

                ModelStatusRow(
                    name = "MiniFASNetV2 活体防伪",
                    ready = livenessReady,
                    status = displayMiniFASNetStatus
                )

                if (loadedCount < 3) {

                    Spacer(modifier = Modifier.height(6.dp))

                    TextButton(
                        onClick = {
                            scope.launch {
                                loadScrfdModel()
                                if (!useAiProcess) {
                                    loadEdgeFaceModel()
                                    loadMiniFASNetModel()
                                } else {
                                    aiClient.reconnectNow()
                                }
                            }
                        },
                        enabled = !isLoading &&
                                !isEdgeFaceLoading &&
                                !isMiniFASNetLoading
                    ) {
                        Text("重新加载未就绪的模型")
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // ==================================================
        // 运行架构 / IPC 调试面板
        // ==================================================

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp)
        ) {

            Column(modifier = Modifier.padding(16.dp)) {

                Row(verticalAlignment = Alignment.CenterVertically) {

                    Text(
                        text = "运行架构",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )

                    StatusPill(
                        text = if (useAiProcess) "双进程" else "单进程",
                        positive = useAiProcess
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {

                    Column(modifier = Modifier.weight(1f)) {

                        Text(
                            text = "AI 推理独立进程",
                            style = MaterialTheme.typography.bodyMedium
                        )

                        Text(
                            text = "活体 + 特征提取走 Binder；人脸检测需整帧数据，留在主进程",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Switch(
                        checked = useAiProcess,
                        onCheckedChange = { useAiProcess = it }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                InfoLine(
                    label = "主进程 PID",
                    value = aiSnapshot.mainPid.toString()
                )

                InfoLine(
                    label = "推理进程 PID",
                    value = if (aiSnapshot.servicePid > 0) {
                        aiSnapshot.servicePid.toString()
                    } else {
                        "—"
                    }
                )

                InfoLine(
                    label = "服务连接",
                    value = buildString {
                        append(aiSnapshot.state.label)
                        if (aiSnapshot.rebindAttempt > 0) {
                            append("（已重连 ${aiSnapshot.rebindAttempt} 次）")
                        }
                    }
                )

                InfoLine(
                    label = "IPC 请求",
                    value = "${aiSnapshot.totalCalls} 次  " +
                            "成功 ${aiSnapshot.okCalls} / 失败 ${aiSnapshot.failedCalls} / " +
                            "超时 ${aiSnapshot.timeoutCalls}"
                )

                InfoLine(
                    label = "平均时延",
                    value = if (aiSnapshot.okCalls > 0) {
                        "%.1f ms（峰值 %d ms）".format(
                            aiSnapshot.avgCostMs,
                            aiSnapshot.maxCostMs
                        )
                    } else {
                        "—"
                    }
                )

                if (useAiProcess) {

                    InfoLine(
                        label = "进程内存",
                        value = buildString {
                            append("主 ${aiSnapshot.mainPssKb / 1024} MB")
                            append(" · 推理 ")
                            append(
                                if (aiSnapshot.servicePssKb > 0) {
                                    "${aiSnapshot.servicePssKb / 1024} MB"
                                } else {
                                    "—"
                                }
                            )
                        }
                    )
                }

                aiSnapshot.lastError?.let { error ->

                    InfoLine(
                        label = "最近异常",
                        value = error
                    )
                }

                if (aiSnapshot.records.isNotEmpty()) {

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "最近 IPC 流水",
                        style = MaterialTheme.typography.labelMedium
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    aiSnapshot.records.takeLast(6).reversed().forEach { record ->

                        Text(
                            text = "#${record.seq}  ${record.kind} · " +
                                    "${record.costMs} ms · ${record.status} · " +
                                    "pid ${record.servicePid}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {

                    OutlinedButton(
                        onClick = { aiClient.crashServiceForTest() },
                        modifier = Modifier.weight(1f),
                        enabled = useAiProcess &&
                                aiSnapshot.state ==
                                AiServiceClient.ConnectionState.CONNECTED
                    ) {
                        Text("模拟服务崩溃", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = { aiClient.reconnectNow() },
                        modifier = Modifier.weight(1f),
                        enabled = useAiProcess
                    ) {
                        Text("重新连接", fontSize = 12.sp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // ==================================================
        // 系统运行状态 / OS 机制调试面板
        // ==================================================

        OsDebugPanel(
            ipcSnapshot = aiSnapshot,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = databaseStatus,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(12.dp))
    }

    // ==================================================
    // 人脸注册窗口
    // ==================================================

    if (showRegisterDialog) {

        Dialog(
            onDismissRequest = {
                showRegisterDialog = false
            }
        ) {

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge
            ) {

                Column(
                    modifier = Modifier
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {

                        Text(
                            text = "人脸注册",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f)
                        )

                        TextButton(
                            onClick = {
                                showRegisterDialog = false
                            }
                        ) {
                            Text("关闭")
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "注册前请确认当前人脸本人已经知情并同意采集和使用人脸特征。",
                        style = MaterialTheme.typography.bodyMedium
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = personName,
                        onValueChange = {
                            personName = it
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text("请输入注册人的姓名")
                        },
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {

                        Checkbox(
                            checked = consentGiven,
                            onCheckedChange = {
                                consentGiven = it
                            }
                        )

                        Text(
                            text = "我已获得当前人脸本人明确同意，允许在本设备本地保存和使用其人脸特征用于身份识别。"
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = registerStatus,
                        style = MaterialTheme.typography.bodyMedium
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = {

                            val name = personName.trim()
                            val feature = getCurrentFaceFeature()

                            when {

                                name.isBlank() -> {
                                    registerStatus = "请先输入姓名"
                                }

                                !consentGiven -> {
                                    registerStatus =
                                        "请先获得本人同意并勾选确认"
                                }

                                !livenessReady -> {
                                    registerStatus =
                                        "请先等待活体检测模型就绪"
                                }

                                feature == null -> {
                                    registerStatus =
                                        "活体检测尚未通过或人脸特征已过期"
                                }

                                isRegistering -> Unit

                                else -> {

                                    isRegistering = true
                                    registerStatus = "正在检查并保存模板..."

                                    scope.launch {

                                        try {

                                            val result =
                                                withContext(Dispatchers.IO) {

                                                    FaceDatabase.register(
                                                        name = name,
                                                        feature = feature,
                                                        consentAtMillis =
                                                            System.currentTimeMillis()
                                                    )
                                                }

                                            refreshDatabaseState()

                                            registerStatus = when (
                                                result.status
                                            ) {

                                                RegisterStatus.REGISTERED ->
                                                    "注册成功：$name，模板已保存"

                                                RegisterStatus.UPDATED ->
                                                    "重复注册：已更新 $name 的人脸模板"

                                                RegisterStatus.DUPLICATE_FACE ->
                                                    "注册失败：该人脸已登记为“${result.existingName}”，不能使用不同姓名重复注册"

                                                RegisterStatus.NAME_ALREADY_EXISTS ->
                                                    "注册失败：姓名“$name”已经被其他人使用"

                                                RegisterStatus.INVALID_NAME ->
                                                    "姓名无效"

                                                RegisterStatus.INVALID_FEATURE ->
                                                    "人脸特征数据无效，请重新采集"

                                                RegisterStatus.NOT_INITIALIZED ->
                                                    "数据库尚未初始化"

                                                RegisterStatus.SAVE_FAILED ->
                                                    "保存失败，原有模板已保留"
                                            }

                                            Log.d(
                                                "FaceRegister",
                                                "注册结果：${result.status}"
                                            )

                                        } catch (e: Exception) {

                                            registerStatus =
                                                "注册异常：${e.message}"

                                            Log.e(
                                                "FaceRegister",
                                                "注册失败",
                                                e
                                            )

                                        } finally {
                                            isRegistering = false
                                        }
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = personName.isNotBlank() &&
                                consentGiven &&
                                databaseReady &&
                                !isRegistering
                    ) {
                        Text(
                            if (isRegistering) {
                                "正在注册..."
                            } else {
                                "同意并确认注册"
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "当前已注册：$registeredCount 人",
                        style = MaterialTheme.typography.bodySmall
                    )

                    TextButton(
                        onClick = {
                            showRegisterDialog = false
                        }
                    ) {
                        Text("返回主界面")
                    }
                }
            }
        }
    }

    // ==================================================
    // 身份识别窗口
    // ==================================================

    if (showIdentifyDialog) {

        Dialog(
            onDismissRequest = {
                showIdentifyDialog = false
            }
        ) {

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge
            ) {

                Column(
                    modifier = Modifier
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {

                        Text(
                            text = "身份识别",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f)
                        )

                        TextButton(
                            onClick = {
                                showIdentifyDialog = false
                            }
                        ) {
                            Text("关闭")
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Text(
                        text = identifyMessage,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (identifyResult?.isKnown == true) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    if (identifyResult != null) {

                        val result = identifyResult!!

                        if (result.isKnown) {

                            Text("识别对象")

                            Text(
                                text = result.name ?: "未知",
                                style = MaterialTheme.typography.headlineMedium
                            )

                        } else {

                            Text(
                                text = "未知身份",
                                style = MaterialTheme.typography.headlineSmall
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "最高相似度：${
                                "%.2f".format(result.similarity * 100)
                            }%"
                        )

                        Text(
                            text = "识别阈值：${
                                FaceDatabase.RECOGNITION_THRESHOLD * 100
                            }%"
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    HorizontalDivider()

                    Spacer(modifier = Modifier.height(12.dp))

                    Text("已注册人员：$registeredCount 人")

                    registeredNames.forEach { name ->

                        Text(
                            text = "• $name",
                            modifier = Modifier.padding(3.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = {
                            performRecognition()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isRecognizing
                    ) {
                        Text(
                            if (isRecognizing) {
                                "正在识别..."
                            } else {
                                "重新识别"
                            }
                        )
                    }

                    TextButton(
                        onClick = {
                            showIdentifyDialog = false
                        }
                    ) {
                        Text("返回主界面")
                    }
                }
            }
        }
    }

    // ==================================================
    // 模板管理窗口
    // ==================================================

    if (showTemplateDialog) {

        Dialog(
            onDismissRequest = {
                showTemplateDialog = false
            }
        ) {

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge
            ) {

                Column(
                    modifier = Modifier
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {

                        Text(
                            text = "模板管理",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f)
                        )

                        TextButton(
                            onClick = {
                                showTemplateDialog = false
                            }
                        ) {
                            Text("关闭")
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text("当前模板数量：$registeredCount")

                    Spacer(modifier = Modifier.height(12.dp))

                    if (registeredNames.isEmpty()) {

                        Text("当前没有已注册的人脸模板")

                    } else {

                        registeredNames.forEach { name ->

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                            ) {

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {

                                    Text(
                                        text = name,
                                        modifier = Modifier.weight(1f)
                                    )

                                    TextButton(
                                        onClick = {
                                            pendingDeleteName = name
                                        },
                                        enabled = !isDeleting
                                    ) {
                                        Text(
                                            "删除",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    TextButton(
                        onClick = {
                            refreshDatabaseState()
                        }
                    ) {
                        Text("刷新列表")
                    }
                }
            }
        }
    }

    // ==================================================
    // 删除二次确认
    // ==================================================

    if (pendingDeleteName != null) {

        val deleteName = pendingDeleteName!!

        AlertDialog(
            onDismissRequest = {
                if (!isDeleting) {
                    pendingDeleteName = null
                }
            },
            title = {
                Text("删除人脸模板")
            },
            text = {
                Text(
                    "确定删除“$deleteName”的人脸模板吗？删除后，该人员将无法再通过本地人脸识别验证。"
                )
            },
            confirmButton = {

                TextButton(
                    onClick = {

                        if (!isDeleting) {

                            isDeleting = true

                            scope.launch {

                                try {

                                    val success =
                                        withContext(Dispatchers.IO) {
                                            FaceDatabase.delete(deleteName)
                                        }

                                    if (success) {

                                        refreshDatabaseState()

                                        identifyResult = null
                                        identifyMessage = "模板已删除"

                                        Log.d(
                                            "FaceDatabase",
                                            "已删除模板：$deleteName"
                                        )

                                    } else {

                                        databaseStatus =
                                            "模板删除失败，请检查数据库状态"
                                    }

                                } catch (e: Exception) {

                                    databaseStatus =
                                        "删除异常：${e.message}"

                                    Log.e(
                                        "FaceDatabase",
                                        "删除模板失败",
                                        e
                                    )

                                } finally {

                                    isDeleting = false
                                    pendingDeleteName = null
                                }
                            }
                        }
                    },
                    enabled = !isDeleting
                ) {
                    Text(
                        if (isDeleting) "正在删除..." else "确认删除",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {

                TextButton(
                    onClick = {
                        pendingDeleteName = null
                    },
                    enabled = !isDeleting
                ) {
                    Text("取消")
                }
            }
        )
    }

    // ==================================================
    // 模型管理窗口
    // ==================================================

    if (showModelDialog) {

        Dialog(
            onDismissRequest = {
                showModelDialog = false
            }
        ) {

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge
            ) {

                Column(
                    modifier = Modifier
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    Text(
                        text = "模型管理",
                        style = MaterialTheme.typography.titleLarge
                    )

                    Text(
                        text = "三个模型在进入页面时会自动加载，无需手动操作。若某个模型加载失败，可点击下方按钮重试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    ModelStatusRow(
                        name = "SCRFD 人脸检测",
                        ready = scrfdModel != null,
                        status = modelStatus
                    )

                    ModelStatusRow(
                        name = "EdgeFace 特征提取",
                        ready = edgeFaceReady,
                        status = displayEdgeFaceStatus
                    )

                    ModelStatusRow(
                        name = "MiniFASNetV2 活体防伪",
                        ready = livenessReady,
                        status = displayMiniFASNetStatus
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = {
                            scope.launch {
                                loadScrfdModel()
                                if (!useAiProcess) {
                                    loadEdgeFaceModel()
                                    loadMiniFASNetModel()
                                } else {
                                    aiClient.reconnectNow()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = loadedCount < 3 &&
                                !isLoading &&
                                !isEdgeFaceLoading &&
                                !isMiniFASNetLoading
                    ) {
                        Text(
                            if (loadedCount < 3) {
                                "重新加载未就绪的模型"
                            } else {
                                "全部模型已就绪"
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    TextButton(
                        onClick = {
                            showModelDialog = false
                        }
                    ) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}

// ==================================================
// 界面小组件
// ==================================================

@Composable
private fun StatusPill(text: String, positive: Boolean) {

    val container = if (positive) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }

    val content = if (positive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(50)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun SummaryTile(
    modifier: Modifier,
    label: String,
    value: String
) {

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp)
    ) {

        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {

            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ModelStatusRow(
    name: String,
    ready: Boolean,
    status: String
) {

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {

        Box(
            modifier = Modifier
                .size(9.dp)
                .background(
                    color = if (ready) {
                        Color(0xFF2E7D32)
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                    shape = CircleShape
                )
        )

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {

            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium
            )

            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {

        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(96.dp)
        )

        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1f)
        )
    }
}
