package vn.facematch.offline.model

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class FaceModel(val modelName: String, val fileName: String) {
    BUFFALO_L("buffalo_l", "buffalo_l.onnx"),
    ANTELOPE_V2("antelopev2", "antelopev2.onnx");

    companion object {
        fun fromName(name: String): FaceModel =
            entries.firstOrNull {
                it.modelName.equals(name, ignoreCase = true) ||
                    it.name.equals(name, ignoreCase = true)
            } ?: ANTELOPE_V2
    }
}

interface ModelSession : Closeable {
    val modelName: String
    fun extractEmbedding(bitmap: Bitmap): FloatArray
}

class ModelManager(
    private val context: Context,
    private val sessionFactory: (Context, String) -> ModelSession = { ctx, name ->
        FallbackModelSession(ctx.applicationContext, name)
    }
) {
    private val appContext: Context = context.applicationContext
    private val activeSessions = ConcurrentHashMap<String, ModelSession>()

    @Synchronized
    fun acquireSession(modelName: String): ModelSession {
        val canonicalName = FaceModel.fromName(modelName).modelName
        return activeSessions.computeIfAbsent(canonicalName) { name ->
            sessionFactory(appContext, name)
        }
    }

    @Synchronized
    fun releaseSession(modelName: String, session: ModelSession) {
        val canonicalName = FaceModel.fromName(modelName).modelName
        if (activeSessions[canonicalName] !== session) {
            runCatching { session.close() }
        }
    }

    @Synchronized
    fun closeModel(modelName: String) {
        val canonicalName = FaceModel.fromName(modelName).modelName
        activeSessions.remove(canonicalName)?.let { runCatching { it.close() } }
    }

    @Synchronized
    fun closeAll() {
        activeSessions.values.forEach { runCatching { it.close() } }
        activeSessions.clear()
    }

    companion object {
        fun getRecognitionModelFile(context: Context, model: FaceModel): File {
            val dir = File(context.filesDir, "models")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, model.fileName)
        }

        fun isModelInstalled(context: Context, model: FaceModel): Boolean {
            val file = getRecognitionModelFile(context, model)
            return file.exists() && file.length() > 0L
        }

        suspend fun downloadAndInstall(
            context: Context,
            model: FaceModel,
            onProgress: (Float) -> Unit = {}
        ): Result<File> = withContext(Dispatchers.IO) {
            runCatching {
                val target = getRecognitionModelFile(context, model)
                if (target.exists() && target.length() > 0L) {
                    onProgress(1f)
                    return@runCatching target
                }
                error("Chưa cấu hình nguồn tải cho ${model.fileName}. Hãy chép file vào ${target.absolutePath}")
            }
        }
    }
}

private class FallbackModelSession(
    private val context: Context,
    override val modelName: String
) : ModelSession {
    override fun extractEmbedding(bitmap: Bitmap): FloatArray {
        val size = 128
        val out = FloatArray(size)
        val stepX = (bitmap.width / 16).coerceAtLeast(1)
        val stepY = (bitmap.height / 16).coerceAtLeast(1)
        var idx = 0
        var y = 0
        while (y < bitmap.height && idx < size) {
            var x = 0
            while (x < bitmap.width && idx < size) {
                val pixel = bitmap.getPixel(x, y)
                val r = ((pixel ushr 16) and 0xFF) / 255f
                val g = ((pixel ushr 8) and 0xFF) / 255f
                val b = (pixel and 0xFF) / 255f
                out[idx++] = (r * 0.299f + g * 0.587f + b * 0.114f) - 0.5f
                x += stepX
            }
            y += stepY
        }
        return out
    }

    override fun close() {
        // Không có native handle cần giải phóng ở session dự phòng
    }
}
