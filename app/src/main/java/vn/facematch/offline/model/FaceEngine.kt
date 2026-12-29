package vn.facematch.offline.model

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

class FaceEngine(
    private val context: Context,
    private val modelManager: ModelManager = ModelManager(context),
    private val dualRunner: DualModelRunner = DualModelRunner(modelManager)
) {
    private val appContext: Context = context.applicationContext

    fun isLowMemory(minFreeMb: Long = 350L): Boolean {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024L * 1024L)
        return info.lowMemory || availMb < minFreeMb
    }

    suspend fun comparePair(
        refUri: Uri,
        targetUri: Uri,
        useDualModels: Boolean,
        activeSingleModel: String = FaceModel.ANTELOPE_V2.modelName,
        buffaloWeight: Float = 0.5f,
        antelopeWeight: Float = 0.5f
    ): PairScore = withContext(Dispatchers.Default) {
        if (useDualModels && !isLowMemory()) {
            dualRunner.matchPairConcurrent(
                refUri = refUri,
                targetUri = targetUri,
                context = appContext,
                buffaloWeight = buffaloWeight,
                antelopeWeight = antelopeWeight
            )
        } else {
            val canonical = FaceModel.fromName(activeSingleModel)
            val score = runSingleModelScore(refUri, targetUri, canonical.modelName)
            if (canonical == FaceModel.BUFFALO_L) {
                PairScore(buffalo = score, antelope = 0f, combined = score)
            } else {
                PairScore(buffalo = 0f, antelope = score, combined = score)
            }
        }
    }

    private fun runSingleModelScore(
        refUri: Uri,
        targetUri: Uri,
        modelName: String
    ): Float {
        val session = modelManager.acquireSession(modelName)
        var refBmp: Bitmap? = null
        var tgtBmp: Bitmap? = null
        return try {
            refBmp = decodeForEngine(refUri, 640)
            val refEmb = session.extractEmbedding(refBmp)
            refBmp.recycle()
            refBmp = null

            tgtBmp = decodeForEngine(targetUri, 640)
            val tgtEmb = session.extractEmbedding(tgtBmp)
            cosine(refEmb, tgtEmb)
        } finally {
            refBmp?.let { if (!it.isRecycled) it.recycle() }
            tgtBmp?.let { if (!it.isRecycled) it.recycle() }
            modelManager.releaseSession(modelName, session)
        }
    }

    private fun decodeForEngine(uri: Uri, maxSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val w = bounds.outWidth.coerceAtLeast(1)
        val h = bounds.outHeight.coerceAtLeast(1)
        var sample = 1
        while (maxOf(w / sample, h / sample) > maxSide) sample *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: error("Không thể đọc ảnh từ Uri: $uri")
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var nA = 0.0
        var nB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            nA += a[i] * a[i]
            nB += b[i] * b[i]
        }
        val d = sqrt(nA) * sqrt(nB)
        return if (d == 0.0) 0f else (dot / d).toFloat()
    }

    fun release() {
        modelManager.closeAll()
    }
}
