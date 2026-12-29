package vn.facematch.offline.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.max
import kotlin.math.sqrt

data class PairScore(
    val buffalo: Float,
    val antelope: Float,
    val combined: Float
)

class DualModelRunner(
    private val modelManager: ModelManager,
    private val ioGate: Semaphore = Semaphore(2)
) {
    suspend fun matchPairConcurrent(
        refUri: Uri,
        targetUri: Uri,
        context: Context,
        buffaloWeight: Float = 0.5f,
        antelopeWeight: Float = 0.5f
    ): PairScore = coroutineScope {
        val appContext = context.applicationContext

        val refEmbA = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(appContext, FaceModel.BUFFALO_L.modelName, refUri) }
        }
        val refEmbB = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(appContext, FaceModel.ANTELOPE_V2.modelName, refUri) }
        }
        val tgtEmbA = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(appContext, FaceModel.BUFFALO_L.modelName, targetUri) }
        }
        val tgtEmbB = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(appContext, FaceModel.ANTELOPE_V2.modelName, targetUri) }
        }

        val scoreA = cosineSimilarity(refEmbA.await(), tgtEmbA.await())
        val scoreB = cosineSimilarity(refEmbB.await(), tgtEmbB.await())
        val weightSum = (buffaloWeight + antelopeWeight).takeIf { it > 0f } ?: 1f
        val combined = (buffaloWeight * scoreA + antelopeWeight * scoreB) / weightSum

        PairScore(buffalo = scoreA, antelope = scoreB, combined = combined)
    }

    private fun runSingleModel(context: Context, modelName: String, uri: Uri): FloatArray {
        val session = modelManager.acquireSession(modelName)
        var bitmap: Bitmap? = null
        try {
            val decoded = decodeSampledBitmap(context, uri, maxSide = 640)
                ?: error("Không thể giải mã ảnh từ Uri: $uri")
            bitmap = decoded
            return session.extractEmbedding(decoded)
        } finally {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            modelManager.releaseSession(modelName, session)
        }
    }

    private fun decodeSampledBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }

        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null

        var sampleSize = 1
        while (max(width / sampleSize, height / sampleSize) > maxSide) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        }
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val va = a[i].toDouble()
            val vb = b[i].toDouble()
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0.0) 0f else (dot / denom).toFloat()
    }
}
