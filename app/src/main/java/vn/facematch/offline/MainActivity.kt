package vn.facematch.offline

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.facematch.offline.model.FaceEngine
import vn.facematch.offline.model.FaceModel
import vn.facematch.offline.model.ModelManager
import vn.facematch.offline.model.PairScore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    FaceMatchScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
private fun FaceMatchScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val modelManager = remember(context) { ModelManager(context) }
    val faceEngine = remember(context, modelManager) {
        FaceEngine(context = context, modelManager = modelManager)
    }

    DisposableEffect(faceEngine) {
        onDispose { faceEngine.release() }
    }

    var buffaloInstalled by remember {
        mutableStateOf(ModelManager.isModelInstalled(context, FaceModel.BUFFALO_L))
    }
    var antelopeInstalled by remember {
        mutableStateOf(ModelManager.isModelInstalled(context, FaceModel.ANTELOPE_V2))
    }
    var pendingImportModel by remember { mutableStateOf<FaceModel?>(null) }

    var useDualModels by remember { mutableStateOf(true) }
    var threshold by remember { mutableFloatStateOf(FaceModel.ANTELOPE_V2.defaultThreshold) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var isBusy by remember { mutableStateOf(false) }

    var refUri by remember { mutableStateOf<Uri?>(null) }
    var targetUri by remember { mutableStateOf<Uri?>(null) }
    var statusText by remember {
        mutableStateOf(
            if (buffaloInstalled && antelopeInstalled) {
                "Đã cài đủ 2 model. Chọn 2 ảnh để so khớp."
            } else {
                "Tải hoặc nhập đủ 2 model .onnx để dùng offline vĩnh viễn."
            }
        )
    }
    var lastScore by remember { mutableStateOf<PairScore?>(null) }

    fun refreshModelStatus() {
        buffaloInstalled = ModelManager.isModelInstalled(context, FaceModel.BUFFALO_L)
        antelopeInstalled = ModelManager.isModelInstalled(context, FaceModel.ANTELOPE_V2)
    }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val model = pendingImportModel ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isBusy = true
            statusText = "Đang nhập ${model.fileName}..."
            val res = modelManager.importFromUri(model, uri)
            refreshModelStatus()
            statusText = res.fold(
                onSuccess = { "Đã cài vĩnh viễn ${it.name}" },
                onFailure = { it.message ?: "Lỗi nhập model" }
            )
            isBusy = false
        }
    }

    val refImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> refUri = uri }

    val targetImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> targetUri = uri }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("FaceMatch Offline", style = MaterialTheme.typography.headlineSmall)

        Text(
            text = "buffalo_l: ${if (buffaloInstalled) "Đã cài" else "Chưa cài"} (${FaceModel.BUFFALO_L.sizeMB} MB) | " +
                "antelopev2: ${if (antelopeInstalled) "Đã cài" else "Chưa cài"} (${FaceModel.ANTELOPE_V2.sizeMB} MB)"
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                enabled = !isBusy,
                onClick = {
                    pendingImportModel = FaceModel.BUFFALO_L
                    modelPickerLauncher.launch(arrayOf("*/*"))
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Nhập buffalo_l")
            }
            OutlinedButton(
                enabled = !isBusy,
                onClick = {
                    pendingImportModel = FaceModel.ANTELOPE_V2
                    modelPickerLauncher.launch(arrayOf("*/*"))
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Nhập antelopev2")
            }
        }

        Button(
            enabled = !isBusy,
            onClick = {
                scope.launch {
                    isBusy = true
                    refreshModelStatus()
                    downloadProgress = 0f
                    val res = ModelManager.downloadAllModels(context) { model, p ->
                        downloadProgress = p
                        statusText = "Đang tải vĩnh viễn ${model.fileName}: ${(p * 100).toInt()}%"
                    }
                    refreshModelStatus()
                    statusText = res.fold(
                        onSuccess = { "Đã tải & lưu vĩnh viễn đủ 2 model" },
                        onFailure = { it.message ?: "Tải model thất bại" }
                    )
                    isBusy = false
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Tải 2 model vĩnh viễn")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Chạy song song 2 model (tự hạ cấp khi RAM thấp)",
                modifier = Modifier.weight(1f).padding(end = 12.dp)
            )
            Switch(
                checked = useDualModels,
                onCheckedChange = { useDualModels = it }
            )
        }

        Text("Ngưỡng khớp: ${"%.2f".format(threshold)}")
        Slider(
            value = threshold,
            onValueChange = { threshold = it },
            valueRange = 0.2f..0.8f
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                UriPreview(uri = refUri, label = "Ảnh gốc")
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { refImageLauncher.launch("image/*") }) {
                    Text("Chọn ảnh gốc")
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                UriPreview(uri = targetUri, label = "Ảnh đối chiếu")
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { targetImageLauncher.launch("image/*") }) {
                    Text("Chọn ảnh đối chiếu")
                }
            }
        }

        if (isBusy) {
            LinearProgressIndicator(
                progress = { downloadProgress },
                modifier = Modifier.fillMaxWidth()
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                enabled = !isBusy,
                onClick = {
                    scope.launch {
                        isBusy = true
                        refreshModelStatus()
                        downloadProgress = 0f
                        val res = ModelManager.downloadAllModels(context) { model, p ->
                            downloadProgress = p
                            statusText = "Đang kiểm tra/cài ${model.fileName}: ${(p * 100).toInt()}%"
                        }
                        refreshModelStatus()
                        statusText = res.fold(
                            onSuccess = { "Đã sẵn sàng đủ 2 model offline" },
                            onFailure = { it.message ?: "Kiểm tra model thất bại" }
                        )
                        isBusy = false
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Kiểm tra / Cài model")
            }

            Button(
                enabled = !isBusy && refUri != null && targetUri != null,
                onClick = {
                    val rUri = refUri ?: return@Button
                    val tUri = targetUri ?: return@Button
                    scope.launch {
                        isBusy = true
                        downloadProgress = 0f
                        val effectiveDual = useDualModels && !faceEngine.isLowMemory()
                        statusText = if (effectiveDual) {
                            "Đang đối chiếu dual-model..."
                        } else {
                            "Đang đối chiếu single-model (fallback)..."
                        }
                        val activeModel = if (antelopeInstalled) {
                            FaceModel.ANTELOPE_V2.modelName
                        } else {
                            FaceModel.BUFFALO_L.modelName
                        }
                        val result = runCatching {
                            faceEngine.comparePair(
                                refUri = rUri,
                                targetUri = tUri,
                                useDualModels = effectiveDual,
                                activeSingleModel = activeModel
                            )
                        }
                        result.fold(
                            onSuccess = { score ->
                                lastScore = score
                                val matched = score.combined >= threshold
                                statusText = if (matched) "KHỚP" else "KHÔNG KHỚP"
                            },
                            onFailure = { err ->
                                lastScore = null
                                statusText = err.message ?: "Lỗi suy luận"
                            }
                        )
                        isBusy = false
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("So khớp")
            }
        }

        Text(text = statusText, style = MaterialTheme.typography.titleMedium)

        lastScore?.let { score ->
            Text(
                text = "buffalo=${"%.3f".format(score.buffalo)} | " +
                    "antelope=${"%.3f".format(score.antelope)} | " +
                    "combined=${"%.3f".format(score.combined)}"
            )
        }
    }
}

@Composable
private fun UriPreview(uri: Uri?, label: String) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(uri) {
        bitmap?.let { if (!it.isRecycled) it.recycle() }
        bitmap = null
        if (uri != null) {
            bitmap = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        }
    }

    DisposableEffect(uri) {
        onDispose {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            bitmap = null
        }
    }

    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = label,
            modifier = Modifier.size(120.dp),
            contentScale = ContentScale.Crop
        )
    } else {
        Text(text = label, modifier = Modifier.padding(vertical = 44.dp))
    }
}
i = refUri ?: return@Button
                    val tUri = targetUri ?: return@Button
                    scope.launch {
                        isBusy = true
                        downloadProgress = 0f
                        val effectiveDual = useDualModels && !faceEngine.isLowMemory()
                        statusText = if (effectiveDual) {
                            "Đang đối chiếu dual-model..."
                        } else {
                            "Đang đối chiếu single-model (fallback)..."
                        }
                        val activeModel = if (antelopeInstalled) {
                            FaceModel.ANTELOPE_V2.modelName
                        } else {
                            FaceModel.BUFFALO_L.modelName
                        }
                        val result = runCatching {
                            faceEngine.comparePair(
                                refUri = rUri,
                                targetUri = tUri,
                                useDualModels = effectiveDual,
                                activeSingleModel = activeModel
                            )
                        }
                        result.fold(
                            onSuccess = { score ->
                                lastScore = score
                                val matched = score.combined >= threshold
                                statusText = if (matched) "KHỚP" else "KHÔNG KHỚP"
                            },
                            onFailure = { err ->
                                lastScore = null
                                statusText = err.message ?: "Lỗi suy luận"
                            }
                        )
                        isBusy = false
                    }
                }
            ) {
                Text("So khớp")
            }
        }

        Text(text = statusText, style = MaterialTheme.typography.titleMedium)

        lastScore?.let { score ->
            Text(
                text = "buffalo=${"%.3f".format(score.buffalo)} | " +
                    "antelope=${"%.3f".format(score.antelope)} | " +
                    "combined=${"%.3f".format(score.combined)}"
            )
        }
    }
}

@Composable
private fun UriPreview(uri: Uri?, label: String) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(uri) {
        bitmap?.let { if (!it.isRecycled) it.recycle() }
        bitmap = null
        if (uri != null) {
            bitmap = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        }
    }

    DisposableEffect(uri) {
        onDispose {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            bitmap = null
        }
    }

    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = label,
            modifier = Modifier.size(120.dp),
            contentScale = ContentScale.Crop
        )
    } else {
        Text(text = label, modifier = Modifier.padding(vertical = 44.dp))
    }
}
