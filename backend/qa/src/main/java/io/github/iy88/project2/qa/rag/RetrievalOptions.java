package io.github.iy88.project2.qa.rag;

/** Retrieval scoring controls; defaults leave rerank uncalibrated and history vectors disabled. */
public record RetrievalOptions(Double rerankMinScore, boolean historyVectorEnhancementEnabled,
        double historyVectorWeight) {
    public RetrievalOptions {
        if (rerankMinScore != null && (!Double.isFinite(rerankMinScore)
                || rerankMinScore < 0.0 || rerankMinScore > 1.0)) {
            throw new IllegalArgumentException("rerankMinScore must be within 0..1");
        }
        if (!Double.isFinite(historyVectorWeight) || historyVectorWeight < 0.0
                || historyVectorWeight > 1.0) {
            throw new IllegalArgumentException("historyVectorWeight must be within 0..1");
        }
    }

    public static RetrievalOptions defaults() {
        return new RetrievalOptions(null, false, 0.0);
    }

    public boolean historyEnhancementActive() {
        return historyVectorEnhancementEnabled && historyVectorWeight > 0.0;
    }
}
