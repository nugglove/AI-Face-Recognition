
package com.example.myapplication

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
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

    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission()
        ) { granted ->

            hasCameraPermission = granted
            isCameraStarted = granted

            if (!granted) {
                Log.e("Camera", "用户未授予摄像头权限")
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

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "AI 人脸识别系统",
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (isCameraStarted) {
                "摄像头运行中"
            } else {
                "摄像头未启动"
            },
            color = if (isCameraStarted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = databaseStatus,
            style = MaterialTheme.typography.bodySmall
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = livenessMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isLiveVerified) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            }
        )

        Spacer(modifier = Modifier.height(16.dp))

        // ==============================
        // 模块一：人脸采集与检测
        // ==============================

        Card(
            modifier = Modifier.fillMaxWidth()
        ) {

            Column(
                modifier = Modifier.padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

                Text(
                    text = "01  人脸采集与检测",
                    style = MaterialTheme.typography.titleLarge
                )

                Spacer(modifier = Modifier.height(12.dp))

                if (isCameraStarted && hasCameraPermission) {

                    CameraPreview(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp),

                        scrfdModel = scrfdModel,

                        edgeFaceModel = edgeFaceModel,

                        miniFASNetModel = miniFASNetModel,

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
                            .height(320.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("前置摄像头预览区域")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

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
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isCameraStarted
                ) {
                    Text("启动前置摄像头")
                }

                Spacer(modifier = Modifier.height(6.dp))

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
                    modifier = Modifier.fillMaxWidth(),
                    enabled = isCameraStarted
                ) {
                    Text("关闭摄像头")
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ==============================
        // 模块二：人脸注册
        // ==============================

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
                .fillMaxWidth()
                .height(64.dp),
            enabled = databaseReady
        ) {
            Text(
                text = "02  人脸注册",
                style = MaterialTheme.typography.titleMedium
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ==============================
        // 模块三：身份识别
        // ==============================

        Button(
            onClick = {

                showIdentifyDialog = true
                performRecognition()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            enabled = databaseReady
        ) {
            Text(
                text = "03  身份识别",
                style = MaterialTheme.typography.titleMedium
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ==============================
        // 模块四：模板管理
        // ==============================

        OutlinedButton(
            onClick = {
                refreshDatabaseState()
                showTemplateDialog = true
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = databaseReady
        ) {
            Text("04  模板管理与删除")
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ==============================
        // 模型管理
        // ==============================

        OutlinedButton(
            onClick = {
                showModelDialog = true
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("模型管理")
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "已注册人脸：$registeredCount 人",
            style = MaterialTheme.typography.bodyMedium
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

                                miniFASNetModel == null -> {
                                    registerStatus =
                                        "请先加载 MiniFASNetV2 活体检测模型"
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

                    Spacer(modifier = Modifier.height(20.dp))

                    // SCRFD
                    Button(
                        onClick = {

                            if (!isLoading && scrfdModel == null) {

                                isLoading = true
                                modelStatus = "正在加载 SCRFD 模型..."

                                scope.launch {

                                    try {

                                        val loadedModel =
                                            withContext(Dispatchers.IO) {
                                                ScrfdModel(context)
                                            }

                                        scrfdModel = loadedModel
                                        modelStatus = "SCRFD 模型加载成功！"

                                    } catch (e: Exception) {

                                        modelStatus =
                                            "SCRFD 加载失败：${e.message}"

                                        Log.e(
                                            "SCRFD",
                                            "模型加载失败",
                                            e
                                        )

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
                                "正在加载 SCRFD..."
                            } else {
                                "加载 SCRFD 模型"
                            }
                        )
                    }

                    Text(
                        text = modelStatus,
                        style = MaterialTheme.typography.bodySmall
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // EdgeFace
                    Button(
                        onClick = {

                            if (
                                !isEdgeFaceLoading &&
                                edgeFaceModel == null
                            ) {

                                isEdgeFaceLoading = true
                                edgeFaceStatus =
                                    "正在加载 EdgeFace 模型..."

                                scope.launch {

                                    try {

                                        val loadedModel =
                                            withContext(Dispatchers.IO) {
                                                EdgeFaceModel(context)
                                            }

                                        edgeFaceModel = loadedModel

                                        edgeFaceStatus =
                                            "EdgeFace 模型加载成功！"

                                    } catch (e: Exception) {

                                        edgeFaceStatus =
                                            "EdgeFace 加载失败：${e.message}"

                                        Log.e(
                                            "EdgeFace",
                                            "模型加载失败",
                                            e
                                        )

                                    } finally {
                                        isEdgeFaceLoading = false
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isEdgeFaceLoading &&
                                edgeFaceModel == null
                    ) {

                        Text(
                            if (isEdgeFaceLoading) {
                                "正在加载 EdgeFace..."
                            } else {
                                "加载 EdgeFace 模型"
                            }
                        )
                    }

                    Text(
                        text = edgeFaceStatus,
                        style = MaterialTheme.typography.bodySmall
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // MiniFASNetV2
                    Button(
                        onClick = {

                            if (
                                !isMiniFASNetLoading &&
                                miniFASNetModel == null
                            ) {

                                isMiniFASNetLoading = true

                                miniFASNetStatus =
                                    "正在加载 MiniFASNetV2 模型..."

                                scope.launch {

                                    try {

                                        val loadedModel =
                                            withContext(Dispatchers.IO) {
                                                MiniFASNetModel(context)
                                            }

                                        miniFASNetModel = loadedModel

                                        miniFASNetStatus =
                                            "MiniFASNetV2 活体检测模型加载成功！"

                                        Log.d(
                                            "MiniFASNet",
                                            "活体检测模型加载成功"
                                        )

                                    } catch (e: Exception) {

                                        miniFASNetStatus =
                                            "MiniFASNetV2 加载失败：${e.message}"

                                        Log.e(
                                            "MiniFASNet",
                                            "模型加载失败",
                                            e
                                        )

                                    } finally {
                                        isMiniFASNetLoading = false
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isMiniFASNetLoading &&
                                miniFASNetModel == null
                    ) {

                        Text(
                            if (isMiniFASNetLoading) {
                                "正在加载活体检测模型..."
                            } else {
                                "加载 MiniFASNetV2 活体检测模型"
                            }
                        )
                    }

                    Text(
                        text = miniFASNetStatus,
                        style = MaterialTheme.typography.bodySmall
                    )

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
