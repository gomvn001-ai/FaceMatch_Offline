class DualModelRunner(
    private val modelManager: ModelManager,
    private val ioGate: Semaphore = Semaphore(2) // tối đa 2 tác vụ model cùng lúc
) {
    suspend fun matchPairConcurrent(
        refUri: Uri,
        targetUri: Uri,
        context: Context
    ): PairScore = coroutineScope {
        // 1. Chỉ lấy embedding/feature theo từng cặp, tránh giữ nhiều Bitmap lớn
        val refEmbA = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(context, "buffalo_l", refUri) }
        }
        val refEmbB = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(context, "antelopev2", refUri) }
        }
        val tgtEmbA = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(context, "buffalo_l", targetUri) }
        }
        val tgtEmbB = async(Dispatchers.Default) {
            ioGate.withPermit { runSingleModel(context, "antelopev2", targetUri) }
        }

        val scoreA = cosineSimilarity(refEmbA.await(), tgtEmbA.await())
        val scoreB = cosineSimilarity(refEmbB.await(), tgtEmbB.await())
        val combined = 0.5f * scoreA + 0.5f * scoreB

        PairScore(buffalo = scoreA, antelope = scoreB, combined = combined)
    }

    private fun runSingleModel(context: Context, modelName: String, uri: Uri): FloatArray {
        val session = modelManager.acquireSession(modelName)
        var bitmap: Bitmap? = null
        try {
            bitmap = decodeSampledBitmap(context, uri, maxSide = 640)
            return session.extractEmbedding(bitmap)
        } finally {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            modelManager.releaseSession(modelName, session)
        }
    }
}
