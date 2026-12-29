package vn.facematch.offline.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Chạy hoàn toàn bằng CPU và RAM — tuyệt đối không bật GPU / NNAPI / Vulkan delegate.
 */
class FaceEngine(
    private val context: Context,
    private val cpuThreads: Int = 4
) : AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null
    private var loadedModelPath: String? = null

    fun loadModel(onnxFile: File) {
        if (loadedModelPath == onnxFile.absolutePath && session != null) return
        session?.close()
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(cpuThreads.coerceIn(1, Runtime.getRuntime().availableProcessors()))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // CPU Execution Provider ONLY — no addNnapi(), no addGpu()
            setCPUArenaAllocator(true)
        }
        session = env.createSession(onnxFile.absolutePath, options)
        loadedModelPath = onnxFile.absolutePath
    }

    fun extractEmbedding(imageUri: Uri): FloatArray {
        val activeSession = session ?: error("Model chưa được nạp")
        val bitmap = decodeScaledBitmap(imageUri, maxDim = 1920)
        val aligned = Bitmap.createScaledBitmap(bitmap, 112, 112, true)
        if (aligned !== bitmap) bitmap.recycle()

        val inputName = activeSession.inputNames.first()
        val inputBuffer = bitmapToChwFloatBuffer(aligned)
        aligned.recycle()

        val shape = longArrayOf(1, 3, 112, 112)
        OnnxTensor.createTensor(env, inputBuffer, shape).use { tensor ->
            activeSession.run(mapOf(inputName to tensor)).use { results ->
                val raw = (results[0].value as Array<FloatArray>)[0]
                return l2Normalize(raw)
            }
        }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        val len = minOf(a.size, b.size)
        for (i in 0 until len) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom == 0f) 0f else (dot / denom).coerceIn(-1f, 1f)
    }

    private fun decodeScaledBitmap(uri: Uri, maxDim: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        var sampleSize = 1
        while (max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > maxDim) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: error("Không thể đọc ảnh từ bộ nhớ")
    }

    private fun bitmapToChwFloatBuffer(bitmap: Bitmap): FloatBuffer {
        val size = 112
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        val buffer = FloatBuffer.allocate(3 * size * size)
        val planeSize = size * size
        for (i in 0 until planeSize) {
            val p = pixels[i]
            val r = (((p shr 16) and 0xFF) - 127.5f) / 128f
            val g = (((p shr 8) and 0xFF) - 127.5f) / 128f
            val b = ((p and 0xFF) - 127.5f) / 128f
            buffer.put(i, r)
            buffer.put(planeSize + i, g)
            buffer.put(2 * planeSize + i, b)
        }
        return buffer
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0f
        for (v in vec) sumSq += v * v
        val norm = sqrt(sumSq)
        if (norm == 0f) return vec
        return FloatArray(vec.size) { vec[it] / norm }
    }

    override fun close() {
        session?.close()
        session = null
    }
}
