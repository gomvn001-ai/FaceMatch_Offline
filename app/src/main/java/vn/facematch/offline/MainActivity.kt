package vn.facematch.offline

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.facematch.offline.engine.FaceEngine
import vn.facematch.offline.model.FaceModel
import vn.facematch.offline.model.ModelManager

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val modelManager = ModelManager(applicationContext)
        val faceEngine = FaceEngine(applicationContext, cpuThreads = 4)

        setContent {
            MaterialTheme {
                FaceMatchScreen(modelManager, faceEngine)
            }
        }
    }
}

@Composable
fun FaceMatchScreen(modelManager: ModelManager, faceEngine: FaceEngine) {
    val scope = rememberCoroutineScope()
    var selectedModel by remember { mutableStateOf(FaceModel.ANTELOPE_V2) }
    val installedMap = remember {
        mutableStateMapOf(
            FaceModel.BUFFALO_L to modelManager.isModelInstalled(FaceModel.BUFFALO_L),
            FaceModel.ANTELOPE_V2 to modelManager.isModelInstalled(FaceModel.ANTELOPE_V2)
        )
    }
    var refSlots by remember { mutableStateOf(List<Uri?>(10) { null }) }
    var probeSlots by remember { mutableStateOf(List<Uri?>(5) { null }) }
    var statusText by remember { mutableStateOf("Sẵn sàng • Chạy offline bằng CPU & RAM") }
    var threshold by remember { mutableStateOf(selectedModel.defaultThreshold) }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    var activePicker by remember { mutableStateOf<Pair<String, Int>?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = activePicker
        if (uri != null && target != null) {
            if (target.first == "ref") {
                refSlots = refSlots.toMutableList().also { it[target.second] = uri }
            } else {
                probeSlots = probeSlots.toMutableList().also { it[target.second] = uri }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("FaceMatch Offline", style = MaterialTheme.typography.headlineSmall)
            Text(statusText, style = MaterialTheme.typography.bodySmall)
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FaceModel.entries.forEach { model ->
                    val installed = installedMap[model] == true
                    Button(
                        onClick = {
                            if (installed) {
                                selectedModel = model
                                threshold = model.defaultThreshold
                                statusText = "Đã chọn ${model.id}"
                            } else {
                                scope.launch {
                                    statusText = "Đang tải ${model.id} (${model.sizeMB} MB)..."
                                    val res = modelManager.downloadAndInstall(model) { pct, _, _ ->
                                        statusText = "Đang tải ${model.id}: $pct%"
                                    }
                                    if (res.isSuccess) {
                                        installedMap[model] = true
                                        selectedModel = model
                                        statusText = "Đã lưu vĩnh viễn ${model.id} trên máy"
                                    } else {
                                        statusText = "Lỗi tải ${model.id}: ${res.exceptionOrNull()?.message}"
                                    }
                                }
                            }
                        }
                    ) {
                        Text(if (installed) "Dùng ${model.id}" else "Tải ${model.id} (${model.sizeMB}MB)")
                    }
                }
            }
        }

        item {
            Text("Trên: 10 ô ảnh tham chiếu", style = MaterialTheme.typography.titleMedium)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (0 until 5).forEach { i ->
                    OutlinedButton(onClick = { activePicker = "ref" to i; picker.launch("image/*") }, modifier = Modifier.weight(1f)) {
                        Text(if (refSlots[i] != null) "T${i + 1} ✓" else "T${i + 1}")
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (5 until 10).forEach { i ->
                    OutlinedButton(onClick = { activePicker = "ref" to i; picker.launch("image/*") }, modifier = Modifier.weight(1f)) {
                        Text(if (refSlots[i] != null) "T${i + 1} ✓" else "T${i + 1}")
                    }
                }
            }
        }

        item {
            Text("Dưới: 5 ô ảnh cần kiểm tra", style = MaterialTheme.typography.titleMedium)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (0 until 5).forEach { i ->
                    OutlinedButton(onClick = { activePicker = "probe" to i; picker.launch("image/*") }, modifier = Modifier.weight(1f)) {
                        Text(if (probeSlots[i] != null) "D${i + 1} ✓" else "D${i + 1}")
                    }
                }
            }
        }

        item {
            Button(
                onClick = {
                    val modelFile = modelManager.getRecognitionModelFile(selectedModel)
                    if (modelFile == null) {
                        statusText = "Vui lòng tải model ${selectedModel.id} trước khi chạy"
                        return@Button
                    }
                    scope.launch {
                        statusText = "Đang trích xuất & so sánh bằng CPU..."
                        val lines = withContext(Dispatchers.Default) {
                            faceEngine.loadModel(modelFile)
                            val refEmb = refSlots.mapIndexedNotNull { idx, uri ->
                                uri?.let { idx to faceEngine.extractEmbedding(it) }
                            }
                            val probeEmb = probeSlots.mapIndexedNotNull { idx, uri ->
                                uri?.let { idx to faceEngine.extractEmbedding(it) }
                            }
                            val out = mutableListOf<String>()
                            for ((pi, pe) in probeEmb) {
                                for ((ri, re) in refEmb) {
                                    val cos = faceEngine.cosineSimilarity(pe, re)
                                    val score = ((cos + 1f) / 2f)
                                    if (score >= threshold) {
                                        out.add("Dưới ${pi + 1} ↔ Trên ${ri + 1}: ${"%.1f".format(score * 100)}% (TRÙNG KHỚP)")
                                    }
                                }
                            }
                            out
                        }
                        results = lines
                        statusText = "Hoàn tất • Tìm thấy ${lines.size} cặp trùng khớp"
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Bắt đầu so sánh (CPU only)")
            }
        }

        items(results.size) { idx ->
            Text(results[idx], style = MaterialTheme.typography.bodyMedium)
        }
    }
}
