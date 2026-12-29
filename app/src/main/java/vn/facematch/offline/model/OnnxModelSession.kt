package vn.facematch.offline.model

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.sqrt

class OnnxModelSession(
    override val modelName: String,
    private val modelFile: File,
    private val inputSize: Int = 112
) : ModelSession {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        require(modelFile.exists() && modelFile.length() > 0L) {
            "File model không hợp lệ: ${modelFile.absolutePath}"
        }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        session = env.createSession(modelFile.absolutePath, opts)
    }

    override fun extractEmbedding(bitmap: Bitmap): FloatArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, inputSize, inputSize, true)
        val pixels = IntArray(inputSize * inputSize)
        scaled.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        if (scaled !== bitmap && !scaled.isRecycled) {
            scaled.recycle()
        }

        val channelSize = inputSize * inputSize
        val chw = FloatArray(3 * channelSize)
        for (i in 0 until channelSize) {
            val p = pixels[i]
            val r = (((p ushr 16) and 0xFF) / 127.5f) - 1f
            val g = (((p ushr 8) and 0xFF) / 127.5f) - 1f
            val b = ((p and 0xFF) / 127.5f) - 1f
            chw[i] = r
            chw[channelSize + i] = g
            chw[2 * channelSize + i] = b
        }

        val inputName = session.inputNames.firstOrNull()
            ?: error("Model ${modelFile.name} không có input tensor")

        val shape = longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val first = results.firstOrNull()?.value
                    ?: error("Model ${modelFile.name} không trả về output")
                val rawEmbedding = flattenEmbedding(first)
                return l2Normalize(rawEmbedding)
            }
        }
    }

    private fun flattenEmbedding(value: Any): FloatArray = when (value) {
        is FloatArray -> value
        is Array<*> -> {
            @Suppress("UNCHECKED_CAST")
            val row = value.firstOrNull() as? FloatArray
                ?: error("Định dạng output tensor không hỗ trợ")
            row
        }
        else -> error("Kiểu output không hỗ trợ: ${value::class.java.name}")
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += v * v
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-12f) return vec
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }

    override fun close() {
        runCatching { session.close() }
    }
}
