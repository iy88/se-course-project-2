package io.github.iy88.project2.contracts.course;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Internal evidence retrieval seam for QA. It reuses the I02 Elasticsearch BM25/kNN projection,
 * verifies candidates against the active PostgreSQL scope and reads the authoritative text and
 * locator from search_vector_snapshot. Course aggregate rankings and page caches are not evidence.
 */
public interface EvidenceSearchPort {
    record Scope(UUID courseId, UUID sectionId, UUID materialVersionId) {
        public static Scope all() {
            return new Scope(null, null, null);
        }
    }

    record Locator(String unitRef, Integer start, Integer end) {
        public Locator {
            if (start != null && start < 0) {
                throw new IllegalArgumentException("A locator start must not be negative");
            }
            if (end != null && end < 0) {
                throw new IllegalArgumentException("A locator end must not be negative");
            }
            if (start != null && end != null && end < start) {
                throw new IllegalArgumentException("A locator end must not precede its start");
            }
        }
    }

    record MediaRef(UUID materialId, UUID materialVersionId, UUID materialFileId, UUID mediaId,
            String mediaType, Locator locator) {
        public MediaRef {
            if (mediaId == null) {
                throw new IllegalArgumentException("A media reference requires an image ID");
            }
            if (mediaType == null || mediaType.isBlank()) {
                throw new IllegalArgumentException("A media reference requires a media type");
            }
        }
    }

    record Query(String text, float[] queryVector, Scope scope, int limit) {
        public Query {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("An evidence query requires text");
            }
            if (queryVector == null || queryVector.length == 0) {
                throw new IllegalArgumentException("An evidence query requires a query vector");
            }
            if (scope == null) {
                throw new IllegalArgumentException("An evidence query requires a scope");
            }
            if (limit < 1 || limit > 100) {
                throw new IllegalArgumentException("An evidence query limit must be between 1 and 100");
            }
            queryVector = queryVector.clone();
        }

        @Override
        public float[] queryVector() {
            return queryVector.clone();
        }
    }

    sealed interface Passage permits Evidence, SectionPassage {
        String evidenceId();
        String title();
        String text();
        String scopeKey();
        String chunkKey();
    }

    record SectionRef(UUID courseId, UUID contentId, UUID sectionId, String kind, long publicationEpoch,
            String modelGeneration, String scopeKey, String chunkKey) {
        public SectionRef {
            Objects.requireNonNull(courseId);
            Objects.requireNonNull(contentId);
            if (!"COURSE_METADATA".equals(kind)) {
                Objects.requireNonNull(sectionId);
            }
            Objects.requireNonNull(kind);
            Objects.requireNonNull(modelGeneration);
            Objects.requireNonNull(scopeKey);
            Objects.requireNonNull(chunkKey);
        }
    }

    record SectionPassage(SectionRef ref, String title, String text) implements Passage {
        public SectionPassage {
            Objects.requireNonNull(ref);
            Objects.requireNonNull(title);
            Objects.requireNonNull(text);
        }

        public String evidenceId() {
            return "section:" + scopeKey() + ":" + chunkKey();
        }

        public String scopeKey() {
            return ref.scopeKey();
        }

        public String chunkKey() {
            return ref.chunkKey();
        }
    }

    record Evidence(String evidenceId, UUID materialId, UUID materialVersionId, UUID materialFileId,
            String chunkKey, String scopeKey, String modelGeneration, long publicationEpoch,
            long sourceRevision, Locator locator, String text, List<MediaRef> mediaRefs, int rank,
            String title) implements Passage {
        public Evidence {
            requireText(evidenceId, "An evidence ID is required");
            if (materialId == null || materialVersionId == null) {
                throw new IllegalArgumentException("Evidence requires its material version identity");
            }
            requireIdentity(chunkKey, scopeKey);
            requireText(modelGeneration, "Evidence requires its model generation");
            if (locator == null || text == null) {
                throw new IllegalArgumentException("Evidence requires its snapshot locator and text");
            }
            if (rank < 1) {
                throw new IllegalArgumentException("Evidence rank starts at one");
            }
            mediaRefs = mediaRefs == null ? List.of() : List.copyOf(mediaRefs);
            title = title == null ? "" : title;
        }

        private static void requireText(String value, String message) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(message);
            }
        }

        private static void requireIdentity(String chunkKey, String scopeKey) {
            if (chunkKey == null || chunkKey.isBlank() || scopeKey == null || scopeKey.isBlank()) {
                throw new IllegalArgumentException("Evidence requires its chunk and scope identity");
            }
        }
    }

    /** Stable identity captured when evidence is selected for persistence or later restoration. */
    record CandidateRef(String evidenceId, UUID materialId, UUID materialVersionId, UUID materialFileId,
            String chunkKey, String scopeKey, String modelGeneration, long publicationEpoch,
            long sourceRevision, int rank) {
        public CandidateRef {
            requireText(evidenceId, "A candidate reference requires its evidence ID");
            if (materialId == null || materialVersionId == null) {
                throw new IllegalArgumentException(
                        "A candidate reference requires its material version identity");
            }
            if (chunkKey == null || chunkKey.isBlank() || scopeKey == null || scopeKey.isBlank()) {
                throw new IllegalArgumentException(
                        "A candidate reference requires its chunk and scope identity");
            }
            requireText(modelGeneration, "A candidate reference requires its model generation");
            if (rank < 1) {
                throw new IllegalArgumentException("A candidate reference rank starts at one");
            }
        }

        public static CandidateRef from(Evidence evidence) {
            Objects.requireNonNull(evidence, "evidence");
            return new CandidateRef(evidence.evidenceId(), evidence.materialId(),
                    evidence.materialVersionId(), evidence.materialFileId(), evidence.chunkKey(),
                    evidence.scopeKey(), evidence.modelGeneration(), evidence.publicationEpoch(),
                    evidence.sourceRevision(), evidence.rank());
        }

        private static void requireText(String value, String message) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(message);
            }
        }
    }

    /** Retrieval channel that produced one ranked hit. */
    enum Channel { BM25, KNN }

    record ChannelHit(Evidence evidence, int rank) {
        public ChannelHit {
            if (evidence == null) {
                throw new IllegalArgumentException("A channel hit requires evidence");
            }
            if (rank < 1) {
                throw new IllegalArgumentException("A channel hit rank starts at one");
            }
        }
    }

    record RankedChannel(Channel channel, List<ChannelHit> hits) {
        public RankedChannel {
            if (channel == null) {
                throw new IllegalArgumentException("A ranked channel requires its channel");
            }
            hits = hits == null ? List.of() : List.copyOf(hits);
        }
    }

    record SectionChannel(Channel channel, List<SectionPassage> hits) {
        public SectionChannel {
            hits = List.copyOf(hits);
        }
    }

    record ChannelResults(List<RankedChannel> channels, List<SectionChannel> sections) {
        public ChannelResults(List<RankedChannel> channels) {
            this(channels, List.of());
        }

        public ChannelResults {
            sections = List.copyOf(sections);
            channels = channels == null ? List.of() : List.copyOf(channels);
        }
    }

    /** Active retrieval embedding binding used to validate optional historical vectors. */
    record EmbeddingTarget(String model, int dimensions, String indexGeneration) {
        public EmbeddingTarget {
            if (model == null || model.isBlank() || dimensions < 1
                    || indexGeneration == null || indexGeneration.isBlank()) {
                throw new IllegalArgumentException("An embedding target requires model, dimensions and generation");
            }
        }
    }

    /**
     * Returns separate BM25 and kNN ranked lists. Failures throw {@link Unavailable} instead of
     * returning an empty result.
     */
    ChannelResults searchByChannel(Query query);

    default List<SectionPassage> restoreSections(Scope scope, List<SectionRef> refs) {
        if (!refs.isEmpty()) {
            throw new Unavailable("EVIDENCE_RESTORE_UNAVAILABLE", "Section retrieval unavailable");
        }
        return List.of();
    }

    /** Returns the current active index embedding binding, or null when the port cannot expose it. */
    default EmbeddingTarget activeEmbeddingTarget() {
        return null;
    }

    /**
     * Restores exact evidence from the authoritative PostgreSQL snapshot without searching
     * Elasticsearch again. Empty references restore to empty; non-empty references fail closed
     * when restoration is not supported.
     */
    default List<Evidence> restore(List<CandidateRef> refs) {
        if (refs != null && refs.isEmpty()) {
            return List.of();
        }
        throw new Unavailable("EVIDENCE_RESTORE_UNAVAILABLE", "Evidence restoration is unavailable");
    }

    enum ValidationState { VALID, INVALID, UNAVAILABLE }

    record ValidationResult(ValidationState state, String reason) {
        public ValidationResult {
            if (state == null) {
                throw new IllegalArgumentException("An evidence validation result requires a state");
            }
        }

        public static ValidationResult valid() {
            return new ValidationResult(ValidationState.VALID, null);
        }

        public static ValidationResult invalid(String reason) {
            return new ValidationResult(ValidationState.INVALID, reason);
        }

        public static ValidationResult unavailable(String reason) {
            return new ValidationResult(ValidationState.UNAVAILABLE, reason);
        }

        public boolean isValid() {
            return state == ValidationState.VALID;
        }
    }

    /** Evidence that is about to be sent to a model and its originating retrieval scope. */
    record Revalidation(Scope scope, List<Evidence> evidence, List<SectionRef> sections) {
        public Revalidation(Scope scope, List<Evidence> evidence) {
            this(scope, evidence, List.of());
        }

        public Revalidation {
            sections = List.copyOf(sections);
            if (scope == null) {
                throw new IllegalArgumentException("Evidence revalidation requires its scope");
            }
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }

        public static Revalidation empty(Scope scope) {
            return new Revalidation(scope, List.of());
        }
    }

    /**
     * Locks the referenced materials, versions and files in stable UUID order inside the caller
     * transaction before the session row is locked. Empty evidence is valid. Implementations that
     * cannot lock fail closed with UNAVAILABLE instead of treating evidence as current.
     */
    default ValidationResult lockEvidenceInTx(Revalidation request) {
        if (request == null) {
            return ValidationResult.unavailable("Evidence revalidation is unavailable");
        }
        if (request.evidence().isEmpty()) {
            return ValidationResult.valid();
        }
        return ValidationResult.unavailable("Evidence locking is unavailable");
    }

    /**
     * Revalidates the exact evidence already locked by {@link #lockEvidenceInTx(Revalidation)}:
     * current material version/file, active retrieval scope generation and snapshot identity.
     */
    default ValidationResult validateLockedEvidenceInTx(Revalidation request) {
        if (request == null) {
            return ValidationResult.unavailable("Evidence revalidation is unavailable");
        }
        if (request.evidence().isEmpty()) {
            return ValidationResult.valid();
        }
        return ValidationResult.unavailable("Evidence validation is unavailable");
    }

    /** A dependency or consistency failure that must not be treated as an empty result. */
    final class Unavailable extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final String code;

        public Unavailable(String code, String message) {
            super(message);
            this.code = code;
        }

        public Unavailable(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
