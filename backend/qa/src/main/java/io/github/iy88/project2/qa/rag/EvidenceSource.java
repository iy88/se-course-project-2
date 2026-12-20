package io.github.iy88.project2.qa.rag;

/** Query and channel provenance retained for one retrieved candidate. */
public record EvidenceSource(String query, String channel, int rank, double score, boolean historical) {
    public EvidenceSource {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("An evidence source requires its query");
        }
        if (channel == null || channel.isBlank()) {
            throw new IllegalArgumentException("An evidence source requires its channel");
        }
        if (rank < 1) {
            throw new IllegalArgumentException("An evidence source rank starts at one");
        }
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("An evidence source score must be finite");
        }
    }
}
