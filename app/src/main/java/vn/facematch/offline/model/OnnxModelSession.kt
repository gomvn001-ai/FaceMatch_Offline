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
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        session = env.createSession(modelFile.absolutePath, options)
    }

    override fun extractEmbedding(bitmap: Bitmap): FloatArray {
        val inputName = session.inputNames.firstOrNull()
            ?: error("Model ${modelFile.name} không có input tensor")

        val resized = Bitmap.createScaledBitmap(bitmap, inputSize, inputSize, true)
        val buffer = bitmapToNchwFloatBuffer(resized)
        if (resized !== bitmap) {
            resized.recycle()
        }

        val shape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
        val inputTensor = OnnxTensor.createTensor(env, buffer, shape)

        val result = session.run(mapOf(inputName to inputTensor))
        try {
            val rawEmbedding = extractEmbeddingFromResult(result)
            return normalizeL2(rawEmbedding)
        } finally {
            result.close()
            inputTensor.close()
        }
    }

    private fun extractEmbeddingFromResult(result: OrtSession.Result): FloatArray {
        if (result.size() <= 0) {
            error("Model ${modelFile.name} trả về output rỗng")
        }

        val entry = result[0]
        val value = entry.value

        return when (value) {
            is OnnxTensor -> extractFloatArrayFromTensor(value)
            is FloatArray -> value
            is Array<*> -> extractFloatArrayFromNestedArray(value)
            else -> error("Kiểu output không hỗ trợ: ${value::class.java.name}")
        }
    }

    private fun extractFloatArrayFromTensor(tensor: OnnxTensor): FloatArray {
        val buf: FloatBuffer = tensor.floatBuffer
            ?: error("OnnxTensor không có floatBuffer")
        val copy = FloatArray(buf.remaining())
        buf.get(copy)
        if (copy.isEmpty()) {
            error("OnnxTensor trả về embedding rỗng")
        }
        return copy
    }

    private fun extractFloatArrayFromNestedArray(array: Array<*>): FloatArray {
        val first = array.firstOrNull()
            ?: error("Output mảng rỗng")
        return when (first) {
            is FloatArray -> first
            is Array<*> -> extractFloatArrayFromNestedArray(first)
            else -> error("Kiểu output không hỗ trợ: ${first::class.java.name}")
        }
    }

    private fun bitmapToNchwFloatBuffer(bitmap: Bitmap): FloatBuffer {
        val totalPixels = inputSize * inputSize
        val pixels = IntArray(totalPixels)
        bitmap.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)

        val buffer = FloatBuffer.allocate(3 * totalPixels)
        val rPlane = FloatArray(totalPixels)
        val gPlane = FloatArray(totalPixels)
        val bPlane = FloatArray(totalPixels)

        for (i in 0 until totalPixels) {
            val px = pixels[i]
            val r = ((px ushr 16) and 0xFF) / 127.5f - 1.0f
            val g = ((px ushr 8) and 0xFF) / 127.5f - 1.0f
            val b = (px and 0xFF) / 127.5f - 1.0f
            rPlane[i] = r
            gPlane[i] = g
            bPlane[i] = b
        }

        buffer.put(rPlane)
        buffer.put(gPlane)
        buffer.put(bPlane)
        buffer.rewind()
        return buffer
    }

    private fun normalizeL2(vector: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vector) {
            sumSq += v * v
        }
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-12f) return vector
        return FloatArray(vector.size) { i -> vector[i] / norm }
    }

    override fun close() {
        runCatching { session.close() }
    }
}
