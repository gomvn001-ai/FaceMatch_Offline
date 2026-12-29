package vn.facematch.offline.model

import android.content.Context
import android.graphics.Bitmap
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
    private val appContext: Context = context.applicationContext
    private val activeSessions = ConcurrentHashMap<String, ModelSession>()

    @Synchronized
    fun acquireSession(modelName: String): ModelSession {
        return activeSessions.computeIfAbsent(modelName) { name ->
            sessionFactory(appContext, name)
        }
    }

    @Synchronized
    fun releaseSession(modelName: String, session: ModelSession) {
        if (activeSessions[modelName] !== session) {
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
