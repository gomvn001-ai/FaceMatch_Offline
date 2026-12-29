package vn.facematch.offline.model

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

enum class FaceModel(
    val id: String,
    val modelName: String,
    val fileName: String,
    val sizeMB: Int,
    val defaultThreshold: Float
) {
    BUFFALO_L(
        id = "buffalo_l",
        modelName = "buffalo_l",
        fileName = "buffalo_l.onnx",
        sizeMB = 166,
        defaultThreshold = 0.45f
    ),
    ANTELOPE_V2(
        id = "antelopev2",
        modelName = "antelopev2",
        fileName = "antelopev2.onnx",
        sizeMB = 380,
        defaultThreshold = 0.45f
    );

    companion object {
        fun fromName(name: String): FaceModel =
            entries.firstOrNull {
                it.id.equals(name, ignoreCase = true) ||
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
        defaultSessionFactory(ctx.applicationContext, name)
    }
) {
    private val appContext: Context = context.applicationContext
    private val activeSessions = ConcurrentHashMap<String, ModelSession>()

    @Synchronized
    fun acquireSession(modelName: String): ModelSession {
        val canonical = FaceModel.fromName(modelName).modelName
        return activeSessions.computeIfAbsent(canonical) { name ->
            sessionFactory(appContext, name)
        }
    }

    @Synchronized
    fun releaseSession(modelName: String, session: ModelSession) {
        val canonical = FaceModel.fromName(modelName).modelName
        if (activeSessions[canonical] !== session) {
            runCatching { session.close() }
        }
    }

    @Synchronized
    fun closeModel(modelName: String) {
        val canonical = FaceModel.fromName(modelName).modelName
        activeSessions.remove(canonical)?.let { runCatching { it.close() } }
    }

    @Synchronized
    fun closeAll() {
        activeSessions.values.forEach { runCatching { it.close() } }
        activeSessions.clear()
    }

    fun getRecognitionModelFile(model: FaceModel): File =
        Companion.getRecognitionModelFile(appContext, model)

    fun isModelInstalled(model: FaceModel): Boolean =
        Companion.isModelInstalled(appContext, model)

    suspend fun importFromUri(model: FaceModel, sourceUri: Uri): Result<File> =
        Companion.importFromUri(appContext, model, sourceUri).also {
            if (it.isSuccess) closeModel(model.modelName)
        }

    suspend fun downloadAndInstall(
        model: FaceModel,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = Companion.downloadAndInstall(appContext, model, onProgress).also {
        if (it.isSuccess) closeModel(model.modelName)
    }

    suspend fun downloadAllModels(
        onModelProgress: (model: FaceModel, progress: Float) -> Unit = { _, _ -> }
    ): Result<List<File>> = Companion.downloadAllModels(appContext, onModelProgress).also {
        if (it.isSuccess) closeAll()
    }

    companion object {
        // Thay bằng URL tải trực tiếp file .onnx thật (ví dụ GitHub Releases / HuggingFace resolve)
        private val downloadUrls: Map<FaceModel, String> = mapOf(
            FaceModel.BUFFALO_L to "https://YOUR_HOST/releases/download/models/buffalo_l.onnx",
            FaceModel.ANTELOPE_V2 to "https://YOUR_HOST/releases/download/models/antelopev2.onnx"
        )

        private const val MIN_MODEL_BYTES = 10L * 1024L * 1024L

        fun defaultSessionFactory(context: Context, modelName: String): ModelSession {
            val model = FaceModel.fromName(modelName)
            val file = getRecognitionModelFile(context, model)
            if (!file.exists() || file.length() <= 0L) {
                error("Chưa cài ${model.fileName} tại ${file.absolutePath}")
            }
            return OnnxModelSession(
                modelName = model.modelName,
                modelFile = file,
                inputSize = 112
            )
        }

        fun getRecognitionModelFile(context: Context, model: FaceModel): File {
            val dir = File(context.filesDir, "models")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, model.fileName)
        }

        fun isModelInstalled(context: Context, model: FaceModel): Boolean {
            val file = getRecognitionModelFile(context, model)
            return file.exists() && file.length() >= MIN_MODEL_BYTES
        }

        private fun validateOnnxFile(file: File, fileName: String) {
            if (!file.exists() || file.length() < MIN_MODEL_BYTES) {
                file.delete()
                error("File $fileName không hợp lệ hoặc tải thiếu (${file.length()} bytes)")
            }
            val header = file.inputStream().use { stream ->
                val buf = ByteArray(32)
                val n = stream.read(buf)
                if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
            }.trimStart()
            if (header.startsWith("<!DOCTYPE", ignoreCase = true) ||
                header.startsWith("<html", ignoreCase = true)
            ) {
                file.delete()
                error("Link tải $fileName trả về trang HTML, không phải file .onnx")
            }
        }

        suspend fun importFromUri(
            context: Context,
            model: FaceModel,
            sourceUri: Uri
        ): Result<File> = withContext(Dispatchers.IO) {
            runCatching {
                val target = getRecognitionModelFile(context, model)
                val temp = File(target.parentFile, "${model.fileName}.part")
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                        output.fd.sync()
                    }
                } ?: error("Không thể mở file đã chọn")

                validateOnnxFile(temp, model.fileName)
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                target
            }
        }

        suspend fun downloadAndInstall(
            context: Context,
            model: FaceModel,
            onProgress: (Float) -> Unit = {}
        ): Result<File> = withContext(Dispatchers.IO) {
            runCatching {
                val target = getRecognitionModelFile(context, model)
                if (isModelInstalled(context, model)) {
                    onProgress(1f)
                    return@runCatching target
                }

                val urlStr = downloadUrls[model]
                    ?.takeIf { it.isNotBlank() && !it.contains("YOUR_HOST") }
                    ?: error("Chưa cấu hình URL tải cho ${model.fileName}. Hãy chọn file .onnx từ máy.")

                val temp = File(target.parentFile, "${model.fileName}.part")
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "FaceMatchOffline/1.0")
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        error("Lỗi HTTP $code khi tải ${model.fileName}")
                    }
                    val total = conn.contentLengthLong.coerceAtLeast(-1L)
                    conn.inputStream.use { input ->
                        FileOutputStream(temp).use { output ->
                            val buf = ByteArray(64 * 1024)
                            var read: Int
                            var downloaded = 0L
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0L) {
                                    onProgress((downloaded.toFloat() / total).coerceIn(0f, 1f))
                                }
                            }
                            output.fd.sync()
                        }
                    }
                } finally {
                    conn.disconnect()
                }

                validateOnnxFile(temp, model.fileName)
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                onProgress(1f)
                target
            }
        }

        suspend fun downloadAllModels(
            context: Context,
            onModelProgress: (model: FaceModel, progress: Float) -> Unit = { _, _ -> }
        ): Result<List<File>> = withContext(Dispatchers.IO) {
            runCatching {
                val installed = mutableListOf<File>()
                for (model in FaceModel.entries) {
                    val file = downloadAndInstall(context, model) { p ->
                        onModelProgress(model, p)
                    }.getOrThrow()
                    installed += file
                }
                installed
            }
        }
    }
}
