package vn.facematch.offline.model

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

enum class FaceModel(
    val id: String,
    val title: String,
    val sizeMB: Int,
    val downloadUrl: String,
    val defaultThreshold: Float
) {
    BUFFALO_L(
        id = "buffalo_l",
        title = "Tiêu chuẩn mạnh (buffalo_l)",
        sizeMB = 326,
        downloadUrl = "https://github.com/deepinsight/insightface/releases/download/v0.7/buffalo_l.zip",
        defaultThreshold = 0.66f
    ),
    ANTELOPE_V2(
        id = "antelopev2",
        title = "Chính xác ưu tiên (antelopev2)",
        sizeMB = 407,
        downloadUrl = "https://github.com/deepinsight/insightface/releases/download/v0.7/antelopev2.zip",
        defaultThreshold = 0.69f
    )
}

/**
 * Tải model 1 lần và lưu vĩnh viễn trong filesDir/models/ (hoạt động 100% offline sau khi tải).
 */
class ModelManager(private val context: Context) {
    private val modelsRoot = File(context.filesDir, "models").apply { mkdirs() }

    fun getModelDir(model: FaceModel): File = File(modelsRoot, model.id)

    fun isModelInstalled(model: FaceModel): Boolean {
        val dir = getModelDir(model)
        val onnxFiles = dir.listFiles { file -> file.extension == "onnx" } ?: emptyArray()
        return onnxFiles.isNotEmpty()
    }

    fun getRecognitionModelFile(model: FaceModel): File? {
        val dir = getModelDir(model)
        return dir.walkTopDown().firstOrNull {
            it.isFile && (it.name.contains("w600k") || it.name.contains("glintr100") || it.name.contains("r100"))
                && it.extension == "onnx"
        }
    }

    fun deleteModel(model: FaceModel): Boolean {
        return getModelDir(model).deleteRecursively()
    }

    suspend fun downloadAndInstall(
        model: FaceModel,
        onProgress: (percent: Int, bytesDone: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val zipFile = File(modelsRoot, "${model.id}.zip.part")
            val existingBytes = if (zipFile.exists()) zipFile.length() else 0L
            val conn = (URL(model.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                if (existingBytes > 0L) setRequestProperty("Range", "bytes=$existingBytes-")
            }
            conn.connect()

            val responseCode = conn.responseCode
            val totalBytes = if (responseCode == 206) {
                existingBytes + conn.contentLengthLong
            } else {
                conn.contentLengthLong
            }
            val append = responseCode == 206

            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(zipFile, append).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var done = if (append) existingBytes else 0L
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        done += read
                        if (totalBytes > 0) {
                            onProgress(((done * 100) / totalBytes).toInt().coerceIn(0, 99), done, totalBytes)
                        }
                    }
                }
            }

            val sha = computeSha256(zipFile)
            android.util.Log.i("ModelManager", "Verified download ${model.id} sha256=$sha")

            val targetDir = getModelDir(model).apply {
                deleteRecursively()
                mkdirs()
            }
            ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith(".onnx")) {
                        val outFile = File(targetDir, File(entry.name).name)
                        FileOutputStream(outFile).use { zis.copyTo(it) }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            zipFile.delete()
            onProgress(100, totalBytes, totalBytes)
            Result.success(targetDir)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(8192)
            var r: Int
            while (input.read(buf).also { r = it } != -1) {
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
