package vn.facematch.offline

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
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
        onDispose {
            faceEngine.release()
        }
    }

    var useDualModels by remember { mutableStateOf(true) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("Sẵn sàng kiểm tra model") }
    var lastScore by remember { mutableStateOf<PairScore?>(null) }

    val buffaloInstalled = remember(context) {
        ModelManager.isModelInstalled(context, FaceModel.BUFFALO_L)
    }
    val antelopeInstalled = remember(context) {
        ModelManager.isModelInstalled(context, FaceModel.ANTELOPE_V2)
    }

    val onProgress: (Float) -> Unit = { progress ->
        downloadProgress = progress.coerceIn(0f, 1f)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "FaceMatch Offline",
            style = MaterialTheme.typography.headlineSmall
        )

        Text(
            text = "buffalo_l: ${if (buffaloInstalled) "Đã cài" else "Chưa cài"} (${FaceModel.BUFFALO_L.sizeMB} MB) | " +
                "antelopev2: ${if (antelopeInstalled) "Đã cài" else "Chưa cài"} (${FaceModel.ANTELOPE_V2.sizeMB} MB)"
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Chạy song song 2 model (tự hạ cấp khi RAM thấp)")
            Switch(
                checked = useDualModels,
                onCheckedChange = { useDualModels = it }
            )
        }

        LinearProgressIndicator(
            progress = { downloadProgress },
            modifier = Modifier.fillMaxWidth()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    scope.launch {
                        statusText = "Đang kiểm tra ${FaceModel.ANTELOPE_V2.fileName}..."
                        val result = ModelManager.downloadAndInstall(
                            context = context,
                            model = FaceModel.ANTELOPE_V2,
                            onProgress = onProgress
                        )
                        statusText = result.fold(
                            onSuccess = { file -> "Sẵn sàng: ${file.name}" },
                            onFailure = { err -> err.message ?: "Lỗi cài đặt model" }
                        )
                    }
                }
            ) {
                Text("Kiểm tra / Cài model")
            }

            Button(
                onClick = {
                    scope.launch {
                        val refUri = Uri.EMPTY
                        val targetUri = Uri.EMPTY
                        statusText = if (useDualModels && !faceEngine.isLowMemory()) {
                            "Đang đối chiếu dual-model..."
                        } else {
                            "Đang đối chiếu single-model (fallback)..."
                        }
                        val score = runCatching {
                            faceEngine.comparePair(
                                refUri = refUri,
                                targetUri = targetUri,
                                useDualModels = useDualModels,
                                activeSingleModel = FaceModel.ANTELOPE_V2.modelName
                            )
                        }.getOrNull()
                        lastScore = score
                        statusText = if (score != null) {
                            "buffalo=${"%.3f".format(score.buffalo)}, " +
                                "antelope=${"%.3f".format(score.antelope)}, " +
                                "combined=${"%.3f".format(score.combined)}"
                        } else {
                            "Chưa có ảnh hợp lệ để đối chiếu"
                        }
                    }
                }
            ) {
                Text("Chạy thử")
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(text = statusText)
        lastScore?.let { score ->
            Text(text = "Ngưỡng mặc định: ${FaceModel.ANTELOPE_V2.defaultThreshold} | Điểm gộp: ${score.combined}")
        }
    }
}
