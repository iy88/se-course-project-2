package io.github.iy88.project2.qa;

import io.github.iy88.project2.core.security.access.AccessLevel;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Public seams owned by the QA session slice. Cross-slice adapters and test doubles implement
 * these interfaces; the session module never reaches into other modules' tables.
 */
public interface QaPorts {
    enum OriginType { DIRECT, COURSE, SECTION, MATERIAL }

    enum PartKind { REASONING_SUMMARY, MATERIAL, GENERAL, NOTICE }

    enum CountKind { EXACT, UPPER_BOUND, UNAVAILABLE }

    enum UsageStatus { PENDING, KNOWN, PARTIAL, UNKNOWN }

    enum DependencyState { VALID, INVALID, UNAVAILABLE }

    enum BudgetState { ALLOW, EXHAUSTED, CONCURRENCY_LIMITED, UNAVAILABLE }

    record MessageRef(String role, UUID versionId) {
        public static MessageRef user(UUID questionVersionId) {
            return new MessageRef("USER", questionVersionId);
        }

        public static MessageRef assistant(UUID answerVersionId) {
            return new MessageRef("ASSISTANT", answerVersionId);
        }
    }

    record OriginSnapshot(OriginType type, UUID courseId, UUID sectionId, UUID materialVersionId,
            QaViews.TitleSnapshots titleSnapshots) { }

    interface SourceAccess {
        OriginSnapshot verifyOrigin(UUID actorId, OriginType type, UUID courseId, UUID sectionId,
                UUID materialVersionId);
    }

    record AttachmentRef(UUID attachmentId, String filename, String mediaType, long sizeBytes,
            Instant expiresAt, boolean available) { }

    interface Attachments {
        List<AttachmentRef> lockConfirmedInTx(UUID actorId, UUID sessionId, List<UUID> attachmentIds);

        List<AttachmentRef> readForSnapshot(UUID actorId, UUID sessionId, Collection<UUID> attachmentIds);

        /** Closes attachment access and schedules cleanup when a session is deleted. */
        void revokeForSessionInTx(UUID sessionId, Instant now);
    }

    record DependencyResult(DependencyState state, String reason) {
        public static DependencyResult valid() {
            return new DependencyResult(DependencyState.VALID, null);
        }
    }

    record DependencySet(UUID actorId, UUID sessionId, List<MessageRef> path,
            Set<UUID> attachmentIds) {
        public DependencySet {
            path = List.copyOf(path);
            attachmentIds = Set.copyOf(attachmentIds);
        }
    }

    record ProbeStamp(String fingerprint) { }

    interface DependencyAccess {
        /** Probes external source state outside any transaction; returns a stamp to revalidate. */
        ProbeStamp probe(DependencySet dependencies);

        /** Locks sources in stable UUID order before the session row is locked. */
        void lockSourcesInTx(DependencySet dependencies);

        /** Revalidates the locked sources against the probe stamp after the session is locked. */
        DependencyResult validateLockedDependenciesInTx(DependencySet dependencies,
                ProbeStamp stamp);
    }

    record NewGeneration(UUID generationId, UUID sessionId, UUID actorId, AccessLevel accessLevel,
            UUID questionVersionId, UUID answerVersionId, UUID requestId, String payloadHash,
            List<MessageRef> orderedContext, OriginSnapshot origin, Instant deadline,
            QaGenerationOptions.Request requestedOptions) {
        public NewGeneration {
            requestedOptions = requestedOptions == null
                    ? QaGenerationOptions.Request.defaults() : requestedOptions;
        }

        public NewGeneration(UUID generationId, UUID sessionId, UUID actorId, AccessLevel accessLevel,
                UUID questionVersionId, UUID answerVersionId, UUID requestId, String payloadHash,
                List<MessageRef> orderedContext, OriginSnapshot origin, Instant deadline) {
            this(generationId, sessionId, actorId, accessLevel, questionVersionId, answerVersionId,
                    requestId, payloadHash, orderedContext, origin, deadline,
                    QaGenerationOptions.Request.defaults());
        }
    }

    record GenerationHandle(UUID generationId, UUID questionVersionId, UUID answerVersionId,
            UUID requestId, String payloadHash, Instant deadline,
            QaGenerationOptions.Resolved options) {
        public GenerationHandle {
            options = options == null ? QaGenerationOptions.defaultResolved() : options;
        }

        public GenerationHandle(UUID generationId, UUID questionVersionId, UUID answerVersionId,
                UUID requestId, String payloadHash, Instant deadline) {
            this(generationId, questionVersionId, answerVersionId, requestId, payloadHash, deadline,
                    QaGenerationOptions.defaultResolved());
        }
    }


    interface GenerationIntake {
        GenerationHandle createInTx(NewGeneration generation);

        Optional<GenerationHandle> findByRequest(UUID sessionId, UUID requestId);

        boolean hasActiveInTx(UUID sessionId);

        boolean intersectsActiveInTx(UUID sessionId, Set<UUID> versionIds);
    }

    record BudgetResult(BudgetState state, Long retryAfterSeconds) { }

    interface BudgetPrecheck {
        BudgetResult precheck(UUID actorId, AccessLevel accessLevel);

        /** Options-aware overload; frozen effective options must come from the accepted generation. */
        default BudgetResult precheck(UUID actorId, AccessLevel accessLevel,
                QaGenerationOptions.Resolved options) {
            return precheck(actorId, accessLevel);
        }
    }

    enum ContextPreflightDisposition {
        READY, DEFERRED_ATTACHMENT, UNAVAILABLE
    }

    record ContextPreflight(ContextPreflightDisposition disposition, QaViews.ContextUsage usage) {
        public ContextPreflight {
            if (usage == null) {
                usage = QaViews.ContextUsage.unavailable();
            }
        }
    }

    interface ContextMeter {
        QaViews.ContextUsage measure(UUID sessionId, List<MessageRef> orderedPath,
                String pendingQuestionText, List<UUID> pendingAttachmentIds);

        /**
         * Internal acceptance preflight. Pending attachments may defer their token measurement to
         * generation, while known text/history metering failures still fail closed.
         */
        default ContextPreflight preflight(UUID sessionId, List<MessageRef> orderedPath,
                String pendingQuestionText, List<UUID> pendingAttachmentIds) {
            QaViews.ContextUsage usage = measure(sessionId, orderedPath, pendingQuestionText,
                    pendingAttachmentIds);
            if (usage == null || "UNAVAILABLE".equals(usage.countKind())) {
                return new ContextPreflight(ContextPreflightDisposition.UNAVAILABLE, usage);
            }
            return new ContextPreflight(ContextPreflightDisposition.READY, usage);
        }
    }

    interface UsageProjection {
        QaViews.QueryTokenUsage readAnswerUsage(UUID answerVersionId);
    }

    /** Read-only frozen generation option projection for snapshots, stages and API wiring. */
    interface GenerationOptionsReader {
        /** Resolves options with the configured model policy for callers performing a precheck. */
        default QaGenerationOptions.Resolved resolve(QaGenerationOptions.Request requested) {
            return QaGenerationOptions.resolve(requested, QaGenerationOptions.Policy.providerDefaultOnly());
        }

        Optional<QaGenerationOptions.Resolved> findResolvedByGeneration(UUID generationId);

        Optional<QaViews.GenerationOptionsView> readByAnswer(UUID answerVersionId);

        default Map<UUID, QaViews.GenerationOptionsView> readByAnswers(Collection<UUID> answerVersionIds) {
            if (answerVersionIds == null || answerVersionIds.isEmpty()) {
                return Map.of();
            }
            java.util.LinkedHashMap<UUID, QaViews.GenerationOptionsView> result =
                    new java.util.LinkedHashMap<>();
            for (UUID answerVersionId : answerVersionIds) {
                readByAnswer(answerVersionId).ifPresent(view -> result.put(answerVersionId, view));
            }
            return Map.copyOf(result);
        }

        QaViews.GenerationCapabilitiesView capabilities();
    }

    record AnswerPart(UUID partId, PartKind kind, String markdown, List<UUID> citationIds) { }

    record Locator(String unitRef, Integer start, Integer end) { }

    record CitationRecord(UUID citationId, UUID answerVersionId, UUID materialId,
            UUID materialVersionId, UUID materialFileId, String titleSnapshot, String fileNameSnapshot,
            String courseTitleSnapshot, List<Locator> locators, String availability, Integer ordinal) {
        public CitationRecord(UUID citationId, UUID answerVersionId, UUID materialId,
                UUID materialVersionId, UUID materialFileId, String titleSnapshot,
                String fileNameSnapshot, String courseTitleSnapshot, List<Locator> locators,
                String availability) {
            this(citationId, answerVersionId, materialId, materialVersionId, materialFileId,
                    titleSnapshot, fileNameSnapshot, courseTitleSnapshot, locators, availability, null);
        }
        public QaViews.CitationView view() {
            List<QaViews.LocatorView> views = locators == null ? List.of() : locators.stream()
                    .map(locator -> new QaViews.LocatorView(locator.unitRef(), locator.start(),
                            locator.end()))
                    .toList();
            return new QaViews.CitationView(citationId, answerVersionId, materialId, materialVersionId,
                    materialFileId, titleSnapshot, fileNameSnapshot, courseTitleSnapshot, views,
                    availability == null ? "UNKNOWN" : availability, ordinal);
        }
    }

    interface ContentReader {
        List<AnswerPart> parts(UUID answerVersionId);

        List<CitationRecord> citationsByAnswer(UUID answerVersionId);

        Optional<CitationRecord> citation(UUID citationId);

        List<CitationRecord> citationsByIds(Collection<UUID> citationIds);
    }

    /**
     * Appends a session projection event inside the caller transaction. Implementations acquire the
     * next stream sequence through {@link QaMutationPort#nextStreamSeqInTx(UUID)}.
     */
    interface QaEventPort {
        long appendInTx(UUID sessionId, UUID answerVersionId, String eventType, Object payload);
    }

    record QuestionActivity(UUID eventId, UUID actorId, String actorRoleSnapshot,
            boolean countsAsStudent, UUID sessionId, UUID questionId, UUID questionVersionId,
            UUID courseId, UUID sectionId, UUID materialVersionId, Instant occurredAt) { }

    interface ActivityPublisher {
        void publish(QuestionActivity activity);
    }

    /** Shared messaging topology supplies the logical event destination and shard routing key. */
    interface ActivityRouter {
        String destination();

        String routingKey(UUID eventId);
    }

    record LockedQa(long historyRevision, long deleteRevision, UUID activeAnswerId) { }

    interface QaMutationPort {
        long nextStreamSeqInTx(UUID sessionId);

        LockedQa lockForGeneration(UUID sessionId, UUID generationId, UUID answerVersionId);

        void validateOwnerAndPath(UUID sessionId, UUID generationId, UUID answerVersionId);

        void completeInTx(UUID generationId, UUID answerVersionId, String terminalState,
                String failureCode, Instant endedAt);
    }

    record AccessStamp(UUID ownerId, long deleteRevision, long historyRevision) { }

    record FrozenMessage(String role, UUID versionId, String text, List<AttachmentRef> attachments) { }

    record FrozenPath(UUID ownerId, OriginSnapshot origin, long historyRevision,
            List<FrozenMessage> orderedMessages, Set<UUID> attachmentIds,
            List<MessageRef> orderedRefs, boolean requestedQueryRewriteEnabled,
            boolean effectiveQueryRewriteEnabled) {
        public FrozenPath {
            // Planning requires an explicit request; the effective flag can only narrow it.
            effectiveQueryRewriteEnabled = requestedQueryRewriteEnabled && effectiveQueryRewriteEnabled;
        }

        public FrozenPath(UUID ownerId, OriginSnapshot origin, long historyRevision,
                List<FrozenMessage> orderedMessages, Set<UUID> attachmentIds,
                List<MessageRef> orderedRefs) {
            this(ownerId, origin, historyRevision, orderedMessages, attachmentIds, orderedRefs,
                    false, false);
        }

        /** Alias used by retrieval stages; only the effective frozen value enables planning. */
        public boolean queryRewriteEnabled() {
            return effectiveQueryRewriteEnabled;
        }
    }

    interface QaReadPort {
        QaViews.SessionSnapshot readOwnedSnapshot(UUID actorId, UUID sessionId, UUID answerVersionId);

        AccessStamp authorizeSubscription(UUID actorId, UUID sessionId, UUID guardRef);

        FrozenPath readFrozenPath(UUID generationId, UUID sessionId, List<MessageRef> orderedRefs);

        FrozenPath readCurrentPath(UUID sessionId, List<MessageRef> orderedRefs);
    }

    record EvidenceBinding(String fingerprint, UUID questionVersionId, UUID answerVersionId,
            List<UUID> citationIds, List<UUID> relatedMaterialIds) { }

    interface FeedbackAuthorizer {
        boolean canReadEvidence(UUID feedbackId, UUID viewerId);
    }

    interface FeedbackEvidencePort {
        EvidenceBinding bindInTx(UUID feedbackId, UUID actorId, String targetType, UUID targetId);

        QaViews.ReadOnlyEvidence readFeedbackEvidence(UUID feedbackId, UUID viewerId);
    }

    interface MessageAttachmentView {
        Map<UUID, List<AttachmentRef>> read(UUID actorId, UUID sessionId, List<UUID> questionVersionIds);
    }
}
