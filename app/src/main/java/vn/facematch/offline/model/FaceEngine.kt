package vn.facematch.offline

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

interface ModelSession : Closeable {
    val modelName: String
    fun extractEmbedding(bitmap: Bitmap): FloatArray
}

class ModelManager(
    private val context: Context,
    private val sessionFactory: (Context, String) -> ModelSession
) {
    private val activeSessions = ConcurrentHashMap<String, ModelSession>()

    @Synchronized
    fun acquireSession(modelName: String): ModelSession {
        return activeSessions.computeIfAbsent(modelName) { name ->
            sessionFactory(context.applicationContext, name)
        }
    }

    @Synchronized
    fun releaseSession(modelName: String, session: ModelSession) {
        // Giữ session nếu đang dùng lại trong lô; chỉ đóng khi giải phóng toàn bộ
        // hoặc chuyển hẳn model để tránh nạp/giải phóng liên tục giữa từng cặp ảnh.
        if (activeSessions[modelName] === session) {
            // Không đóng ngay tại đây để tối ưu tốc độ lô 10x5
        } else {
            runCatching { session.close() }
        }
    }

    @Synchronized
    fun closeModel(modelName: String) {
        activeSessions.remove(modelName)?.let { runCatching { it.close() } }
    }

    @Synchronized
    fun closeAll() {
        activeSessions.values.forEach { runCatching { it.close() } }
        activeSessions.clear()
    }
}

class FaceEngine(
    private val context: Context,
    private val modelManager: ModelManager,
    private val dualRunner: DualModelRunner = DualModelRunner(modelManager)
) {
    fun isLowMemory(minFreeMb: Long = 350L): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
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
        activeSingleModel: String = "antelopev2"
    ): PairScore = withContext(Dispatchers.Default) {
        if (useDualModels && !isLowMemory()) {
            dualRunner.matchPairConcurrent(
                refUri = refUri,
                targetUri = targetUri,
                context = context
            )
        } else {
            // Tự hạ cấp về 1 model khi RAM thấp hoặc người dùng chọn chế độ đơn
            val score = runSingleModelScore(refUri, targetUri, activeSingleModel)
            if (activeSingleModel == "buffalo_l") {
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
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(it, null, bounds)
        }
        val w = bounds.outWidth.coerceAtLeast(1)
        val h = bounds.outHeight.coerceAtLeast(1)
        var sample = 1
        while (maxOf(w / sample, h / sample) > maxSide) sample *= 2

        val opts = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(it, null, opts)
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
        val d = kotlin.math.sqrt(nA) * kotlin.math.sqrt(nB)
        return if (d == 0.0) 0f else (dot / d).toFloat()
    }

    fun release() {
        modelManager.closeAll()
    }
}
