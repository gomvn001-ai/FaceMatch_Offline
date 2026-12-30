package vn.facematch.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.facematch.offline.model.FaceEngine
import vn.facematch.offline.model.FaceModel
import vn.facematch.offline.model.ModelManager
import vn.facematch.offline.model.PairScore

private const val MAX_IMAGES_PER_GROUP = 5

private data class PairComparisonResult(
    val refIndex: Int,
    val targetIndex: Int,
    val score: PairScore
)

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

private fun queryDisplayName(context: Context, uri: Uri): String {
    return context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null
    )?.use { cursor ->
        val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (col >= 0 && cursor.moveToFirst()) cursor.getString(col) else null
    } ?: uri.lastPathSegment.orEmpty()
}

private fun resolveModelFromName(name: String): FaceModel? {
    return when {
        name.contains("buffalo", ignoreCase = true) ||
            name.contains("w600k", ignoreCase = true) -> FaceModel.BUFFALO_L
        name.contains("antelope", ignoreCase = true) ||
            name.contains("glintr100", ignoreCase = true) -> FaceModel.ANTELOPE_V2
        else -> null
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
    var progress by remember { mutableFloatStateOf(0f) }
    var isBusy by remember { mutableStateOf(false) }

    var refUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var targetUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var statusText by remember {
        mutableStateOf(
            if (buffaloInstalled && antelopeInstalled) {
                "Đã cài đủ 2 model. Chọn ảnh gốc & ảnh đối chiếu để so khớp."
            } else {
                "Tải hoặc nhập đủ 2 model .onnx để dùng offline vĩnh viễn."
            }
        )
    }
    var pairResults by remember { mutableStateOf<List<PairComparisonResult>>(emptyList()) }

    fun refreshModelStatus() {
        buffaloInstalled = ModelManager.isModelInstalled(context, FaceModel.BUFFALO_L)
        antelopeInstalled = ModelManager.isModelInstalled(context, FaceModel.ANTELOPE_V2)
    }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val fallbackModel = pendingImportModel ?: FaceModel.BUFFALO_L
        scope.launch {
            isBusy = true
            progress = 0f
            val imported = mutableListOf<String>()
            val errors = mutableListOf<String>()
            val assignedModels = mutableSetOf<FaceModel>()

            uris.forEachIndexed { idx, uri ->
                val displayName = queryDisplayName(context, uri)
                val label = displayName.ifBlank { "File #${idx + 1}" }
                val targetModel = resolveModelFromName(displayName)
                    ?: if (uris.size == 1) {
                        fallbackModel
                    } else if (fallbackModel !in assignedModels &&
                        !ModelManager.isModelInstalled(context, fallbackModel)
                    ) {
                        fallbackModel
                    } else {
                        null
                    }

                if (targetModel == null) {
                    errors += "$label không khớp buffalo_l/antelopev2"
                } else {
                    statusText = "Đang nhập ${targetModel.fileName} (${idx + 1}/${uris.size})..."
                    val res = modelManager.importFromUri(targetModel, uri)
                    res.fold(
                        onSuccess = {
                            imported += it.name
                            assignedModels += targetModel
                        },
                        onFailure = { errors += "$label (${targetModel.fileName}): ${it.message ?: "Lỗi"}" }
                    )
                }
                progress = (idx + 1).toFloat() / uris.size
            }

            refreshModelStatus()
            statusText = when {
                imported.isNotEmpty() && errors.isEmpty() ->
                    "Đã cài vĩnh viễn: ${imported.joinToString(", ")}"
                imported.isNotEmpty() ->
                    "Đã cài: ${imported.joinToString(", ")} | Lỗi: ${errors.joinToString("; ")}"
                else ->
                    errors.joinToString("; ").ifEmpty { "Lỗi nhập model" }
            }
            isBusy = false
        }
    }

    val refImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            refUris = (refUris + uris).distinct().take(MAX_IMAGES_PER_GROUP)
            pairResults = emptyList()
        }
    }

    val targetImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            targetUris = (targetUris + uris).distinct().take(MAX_IMAGES_PER_GROUP)
            pairResults = emptyList()
        }
    }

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
                    progress = 0f
                    val res = ModelManager.downloadAllModels(context) { model, p ->
                        progress = p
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
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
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

        ImageGroupSection(
            title = "Ảnh gốc (${refUris.size}/$MAX_IMAGES_PER_GROUP)",
            buttonText = "Chọn ảnh gốc",
            uris = refUris,
            enabled = !isBusy,
            onAddClick = { refImageLauncher.launch("image/*") },
            onRemoveAt = { index ->
                refUris = refUris.filterIndexed { i, _ -> i != index }
                pairResults = emptyList()
            },
            onClearAll = {
                refUris = emptyList()
                pairResults = emptyList()
            }
        )

        ImageGroupSection(
            title = "Ảnh đối chiếu (${targetUris.size}/$MAX_IMAGES_PER_GROUP)",
            buttonText = "Chọn ảnh đối chiếu",
            uris = targetUris,
            enabled = !isBusy,
            onAddClick = { targetImageLauncher.launch("image/*") },
            onRemoveAt = { index ->
                targetUris = targetUris.filterIndexed { i, _ -> i != index }
                pairResults = emptyList()
            },
            onClearAll = {
                targetUris = emptyList()
                pairResults = emptyList()
            }
        )

        if (isBusy) {
            LinearProgressIndicator(
                progress = { progress },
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
                        progress = 0f
                        val res = ModelManager.downloadAllModels(context) { model, p ->
                            progress = p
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
                enabled = !isBusy && refUris.isNotEmpty() && targetUris.isNotEmpty(),
                onClick = {
                    val refs = refUris
                    val targets = targetUris
                    scope.launch {
                        isBusy = true
                        pairResults = emptyList()
                        progress = 0f

                        val effectiveDual = useDualModels && !faceEngine.isLowMemory()
                        val activeModel = if (antelopeInstalled) {
                            FaceModel.ANTELOPE_V2.modelName
                        } else {
                            FaceModel.BUFFALO_L.modelName
                        }
                        val totalPairs = refs.size * targets.size
                        val collected = mutableListOf<PairComparisonResult>()

                        val batchResult = runCatching {
                            var done = 0
                            for (rIdx in refs.indices) {
                                for (tIdx in targets.indices) {
                                    statusText = if (effectiveDual) {
                                        "Đang so khớp dual-model: ${done + 1}/$totalPairs..."
                                    } else {
                                        "Đang so khớp single-model: ${done + 1}/$totalPairs..."
                                    }
                                    val score = faceEngine.comparePair(
                                        refUri = refs[rIdx],
                                        targetUri = targets[tIdx],
                                        useDualModels = effectiveDual,
                                        activeSingleModel = activeModel
                                    )
                                    collected += PairComparisonResult(
                                        refIndex = rIdx + 1,
                                        targetIndex = tIdx + 1,
                                        score = score
                                    )
                                    done++
                                    progress = done.toFloat() / totalPairs
                                }
                            }
                        }

                        batchResult.fold(
                            onSuccess = {
                                pairResults = collected
                                val avgCombined = collected.map { it.score.combined }.average().toFloat()
                                val matched = avgCombined >= threshold
                                statusText = if (matched) {
                                    "KHỚP (TB combined = ${"%.3f".format(avgCombined)})"
                                } else {
                                    "KHÔNG KHỚP (TB combined = ${"%.3f".format(avgCombined)})"
                                }
                            },
                            onFailure = { err ->
                                pairResults = emptyList()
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

        if (pairResults.isNotEmpty()) {
            val avgBuffalo = pairResults.map { it.score.buffalo }.average()
            val avgAntelope = pairResults.map { it.score.antelope }.average()
            val avgCombined = pairResults.map { it.score.combined }.average()
            val best = pairResults.maxByOrNull { it.score.combined }

            Text(
                text = "Trung bình (${pairResults.size} cặp): " +
                    "buffalo=${"%.3f".format(avgBuffalo)} | " +
                    "antelope=${"%.3f".format(avgAntelope)} | " +
                    "combined=${"%.3f".format(avgCombined)}"
            )
            best?.let {
                Text(
                    text = "Cao nhất: Gốc ${it.refIndex} ↔ ĐC ${it.targetIndex} = " +
                        "${"%.3f".format(it.score.combined)}"
                )
            }
            Spacer(Modifier.height(4.dp))
            pairResults.forEach { item ->
                Text(
                    text = "Gốc ${item.refIndex} ↔ ĐC ${item.targetIndex}: " +
                        "b=${"%.3f".format(item.score.buffalo)} | " +
                        "a=${"%.3f".format(item.score.antelope)} | " +
                        "c=${"%.3f".format(item.score.combined)}",
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun ImageGroupSection(
    title: String,
    buttonText: String,
    uris: List<Uri>,
    enabled: Boolean,
    onAddClick: () -> Unit,
    onRemoveAt: (Int) -> Unit,
    onClearAll: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            if (uris.isNotEmpty()) {
                TextButton(enabled = enabled, onClick = onClearAll) {
                    Text("Xóa tất cả")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (i in 0 until MAX_IMAGES_PER_GROUP) {
                val uri = uris.getOrNull(i)
                val shape = RoundedCornerShape(8.dp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .aspectRatio(1f)
                        .clip(shape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                        .clickable(enabled = enabled && uri != null) { onRemoveAt(i) },
                    contentAlignment = Alignment.Center
                ) {
                    if (uri != null) {
                        UriPreview(uri = uri, label = "Ảnh ${i + 1}")
                    } else {
                        Text(
                            text = "${i + 1}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        OutlinedButton(
            enabled = enabled && uris.size < MAX_IMAGES_PER_GROUP,
            onClick = onAddClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (uris.size >= MAX_IMAGES_PER_GROUP) {
                    "Đã đủ $MAX_IMAGES_PER_GROUP ảnh"
                } else {
                    "$buttonText (tối đa $MAX_IMAGES_PER_GROUP)"
                }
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
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
    } else {
        Text(text = label, fontSize = 11.sp)
    }
}
