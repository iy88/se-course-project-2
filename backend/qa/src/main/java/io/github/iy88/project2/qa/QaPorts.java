package io.github.iy88.project2.qa;

import io.github.iy88.project2.contracts.course.CoursePorts.ActiveCourseIdentity;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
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
    enum OriginType { DIRECT, COURSE, SECTION, MATERIAL, PRACTICE }

    enum CountKind { EXACT, UPPER_BOUND, UNAVAILABLE }

    enum UsageStatus { PENDING, KNOWN, PARTIAL, UNKNOWN }

    enum DependencyState { VALID, INVALID, UNAVAILABLE }

    enum BudgetState { ALLOW, EXHAUSTED, CONCURRENCY_LIMITED, UNAVAILABLE }

    enum RecoveryConfirmation {
        CONFIRMED,
        PENDING;

        public String wireValue() {
            return name();
        }

        public static RecoveryConfirmation from(String value) {
            if (value == null) {
                throw new IllegalArgumentException("A recovery confirmation value is required");
            }
            return valueOf(value);
        }
    }

    /** Two independent original output channels bound to one answer version. */
    enum MessageChannel { CONTENT, THINKING }

    enum ObjectDomain {
        TEMP_ATTACHMENT_ORIGINAL,
        TEMP_ATTACHMENT_IMAGE,
        MATERIAL_FILE,
        MATERIAL_DERIVED_IMAGE
    }

    enum CallStatus {
        PREPARED,
        OUTBOUND_AUTHORIZED,
        SENT,
        SUCCEEDED,
        FAILED,
        UNKNOWN
    }

    enum OutputStatus { NONE, PARTIAL, COMPLETE }

    record MessageRef(String role, UUID versionId) {
        public static MessageRef user(UUID questionVersionId) {
            return new MessageRef("USER", questionVersionId);
        }

        public static MessageRef assistant(UUID answerVersionId) {
            return new MessageRef("ASSISTANT", answerVersionId);
        }
    }

    record OriginSnapshot(OriginType type, UUID courseId, UUID sectionId, UUID materialVersionId,
            QaViews.TitleSnapshots titleSnapshots, PracticeSnapshot practice) {
        public OriginSnapshot(OriginType type, UUID courseId, UUID sectionId, UUID materialVersionId,
                QaViews.TitleSnapshots titleSnapshots) {
            this(type, courseId, sectionId, materialVersionId, titleSnapshots, null);
        }
    }

    record PracticeSnapshot(UUID versionId, Integer questionIndex, ActiveCourseIdentity publication,
            String intro, String text) { }

    interface SourceAccess {
        default OriginSnapshot verifyPractice(UUID courseId, UUID sectionId, UUID versionId, Integer questionIndex) {
            throw QaFailure.unavailable();
        }

        OriginSnapshot verifyOrigin(UUID actorId, OriginType type, UUID courseId, UUID sectionId,
                UUID materialVersionId);
    }

    record AttachmentRef(UUID attachmentId, String filename, String mediaType, long sizeBytes,
            Instant expiresAt, boolean available, UUID objectId, boolean missing) {
        public AttachmentRef(UUID attachmentId, String filename, String mediaType, long sizeBytes,
                Instant expiresAt, boolean available, UUID objectId) {
            this(attachmentId, filename, mediaType, sizeBytes, expiresAt, available, objectId, false);
        }

        public String availabilityAt(Instant now) {
            if (missing) {
                return "MISSING";
            }
            return available && (expiresAt == null || expiresAt.isAfter(now)) ? "AVAILABLE" : "EXPIRED";
        }
    }

    interface Attachments {
        List<AttachmentRef> lockConfirmedInTx(UUID actorId, UUID sessionId, List<UUID> attachmentIds);

        List<AttachmentRef> readForSnapshot(UUID actorId, UUID sessionId, Collection<UUID> attachmentIds);

        /** Closes attachment access and schedules cleanup when a session is deleted. */
        void revokeForSessionInTx(UUID sessionId, Instant now);
    }

    record DependencyResult(DependencyState state, String reason) {
        public static final String NEW_ATTACHMENT_UNAVAILABLE = "NEW_ATTACHMENT_UNAVAILABLE";

        public static DependencyResult valid() {
            return new DependencyResult(DependencyState.VALID, null);
        }
    }

    record DependencySet(UUID actorId, UUID sessionId, List<MessageRef> path,
            Set<UUID> attachmentIds, Set<UUID> newAttachmentIds, List<SectionRef> currentSections) {
        public DependencySet(UUID actorId, UUID sessionId, List<MessageRef> path,
                Set<UUID> attachmentIds, Set<UUID> newAttachmentIds) {
            this(actorId, sessionId, path, attachmentIds, newAttachmentIds, List.of());
        }

        public DependencySet withCurrentSections(List<SectionRef> sections) {
            return new DependencySet(actorId, sessionId, path, attachmentIds, newAttachmentIds, sections);
        }

        public DependencySet(UUID actorId, UUID sessionId, List<MessageRef> path, Set<UUID> attachmentIds) {
            this(actorId, sessionId, path, attachmentIds, Set.of());
        }

        public DependencySet {
            path = List.copyOf(path);
            attachmentIds = Set.copyOf(attachmentIds);
            newAttachmentIds = Set.copyOf(newAttachmentIds);
            currentSections = List.copyOf(currentSections);
        }
    }

    /** Version ids select the lock set only. Re-read the full history under the session lock. */
    record ProbeStamp(String fingerprint, boolean newAttachmentStorageMissing, Set<UUID> historyVersionIds) {
        public ProbeStamp {
            historyVersionIds = Set.copyOf(historyVersionIds);
        }

        public ProbeStamp(String fingerprint, boolean newAttachmentStorageMissing) {
            this(fingerprint, newAttachmentStorageMissing, Set.of());
        }

        public ProbeStamp(String fingerprint) {
            this(fingerprint, false);
        }
    }

    interface DependencyAccess {
        /** Probes external source state outside any transaction; returns a stamp to revalidate. */
        ProbeStamp probe(DependencySet dependencies);

        /** Locks historical sources together with current evidence before locking the session. */
        void lockSourcesInTx(ProbeStamp stamp, List<UUID> currentMaterialIds);

        /** Locks temporary attachments and revalidates all dependencies after the session is locked. */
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

    }

    record GenerationHandle(UUID generationId, UUID questionVersionId, UUID answerVersionId,
            UUID requestId, String payloadHash, Instant deadline,
            QaGenerationOptions.Resolved options) {
        public GenerationHandle {
            if (options == null) {
                throw new IllegalArgumentException("generation options are required");
            }
        }
    }


    record GenerationAdmission(Optional<GenerationHandle> receipt, boolean active) { }

    interface GenerationIntake {
        GenerationHandle createInTx(NewGeneration generation);

        Optional<GenerationHandle> findByRequest(UUID sessionId, UUID requestId);

        GenerationAdmission admissionInTx(UUID sessionId, UUID requestId);

        boolean hasActiveInTx(UUID sessionId);

        boolean intersectsActiveInTx(UUID sessionId, Set<UUID> versionIds);
    }

    record BudgetResult(BudgetState state, Long retryAfterSeconds) { }

    interface BudgetPrecheck {
        BudgetResult precheck(UUID actorId, AccessLevel accessLevel);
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
        ContextPreflight preflight(UUID sessionId, List<MessageRef> orderedPath,
                String pendingQuestionText, List<UUID> pendingAttachmentIds);
    }

    interface UsageProjection {
        QaViews.QueryTokenUsage readAnswerUsage(UUID answerVersionId);

        default Map<UUID, QaViews.QueryTokenUsage> usageByAnswer(List<UUID> ids) {
            Map<UUID, QaViews.QueryTokenUsage> result = new java.util.HashMap<>();
            ids.forEach(id -> result.put(id, readAnswerUsage(id)));
            return result;
        }
    }

    /** Read-only frozen generation option projection for snapshots, stages and API wiring. */
    interface GenerationOptionsReader {
        QaGenerationOptions.Resolved resolve(QaGenerationOptions.Request requested);

        Optional<QaGenerationOptions.Resolved> findResolvedByGeneration(UUID generationId);

        Optional<QaViews.GenerationOptionsView> readByAnswer(UUID answerVersionId);

        Map<UUID, QaViews.GenerationOptionsView> readByAnswers(Collection<UUID> answerVersionIds);

        QaViews.GenerationCapabilitiesView capabilities();
    }

    /** Authoritative original text projection; thinking stays null when absent. */
    record AnswerContent(UUID answerVersionId, String thinking, String content) {
        public AnswerContent {
            if (answerVersionId == null) {
                throw new IllegalArgumentException("answerVersionId is required");
            }
            thinking = thinking == null || thinking.isEmpty() ? null : thinking;
            if (content == null) {
                throw new IllegalArgumentException("answer content is required");
            }
        }
    }

    /** One ordered object reference kept in call history; no bytes, URI or key. */
    record ObjectReference(UUID objectId, ObjectDomain domain, UUID attachmentId,
            UUID materialId, UUID materialVersionId, UUID materialFileId, UUID messageId,
            int messageOrdinal, int contentPosition, String channel) {
        public ObjectReference {
            if (objectId == null || domain == null) {
                throw new IllegalArgumentException("An object reference requires identity and domain");
            }
            if (messageOrdinal < 0 || contentPosition < 0) {
                throw new IllegalArgumentException("Object reference positions must not be negative");
            }
            if (channel != null && !MessageChannel.CONTENT.name().equals(channel)
                    && !MessageChannel.THINKING.name().equals(channel)) {
                throw new IllegalArgumentException("Unknown object reference channel");
            }
        }

    }

    /** Immutable model input/output message; binary media is referenced only by objectId. */
    record LlmMessage(UUID messageId, String role, String source, UUID sourceVersionId,
            String content, String thinking, List<ObjectReference> objectReferences) {
        public LlmMessage {
            if (messageId == null) {
                throw new IllegalArgumentException("A message requires an immutable ID");
            }
            if (role == null || role.isBlank()) {
                throw new IllegalArgumentException("A message requires a role");
            }
            thinking = thinking == null || thinking.isEmpty() ? null : thinking;
            content = content == null ? "" : content;
            objectReferences = objectReferences == null ? List.of() : List.copyOf(objectReferences);
        }

    }

    /** Ordered association of one actual model input message. */
    record LlmCallInput(UUID callId, int ordinal, UUID messageId) {
        public LlmCallInput {
            if (callId == null || messageId == null) {
                throw new IllegalArgumentException("A call input requires callId and messageId");
            }
            if (ordinal < 0) {
                throw new IllegalArgumentException("Call input ordinal must not be negative");
            }
        }
    }

    /** Business metadata recorded for one actual model invocation callId. */
    record LlmCall(UUID callId, UUID answerVersionId, UUID taskId, UUID itemId, String purpose,
            String stage, String provider, String model, String pricingVersion, CallStatus status,
            UUID outputMessageId, OutputStatus outputStatus, Instant startedAt, Instant sentAt,
            Instant endedAt, String failureCode) {
        public LlmCall {
            if (callId == null) {
                throw new IllegalArgumentException("A call trace requires callId");
            }
            if (status == null) {
                throw new IllegalArgumentException("A call trace requires a status");
            }
            outputStatus = outputStatus == null ? OutputStatus.NONE : outputStatus;
            if (outputMessageId == null && outputStatus != OutputStatus.NONE) {
                throw new IllegalArgumentException("An output status requires an output message ID");
            }
        }

        public LlmCall withOutput(UUID messageId, OutputStatus status) {
            return new LlmCall(callId, answerVersionId, taskId, itemId, purpose, stage, provider,
                    model, pricingVersion, this.status, messageId, status, startedAt, sentAt,
                    endedAt, failureCode);
        }
    }

    /** Output association is nullable for calls that produced no text. */
    record CallOutputBinding(UUID callId, UUID outputMessageId, OutputStatus outputStatus,
            Instant boundAt) {
        public CallOutputBinding {
            if (callId == null || outputStatus == null) {
                throw new IllegalArgumentException("An output binding requires callId and status");
            }
            if (outputMessageId == null && outputStatus != OutputStatus.NONE) {
                throw new IllegalArgumentException("An output binding status requires a message ID");
            }
        }
    }

    /** Implemented by the QA call-trace package (L); inputs stay ordered by ordinal. */
    interface LlmTracePort {
        void recordCallInTx(LlmCall call);

        void recordInputsInTx(UUID callId, List<LlmMessage> orderedMessages);

        void recordSentInTx(UUID callId, Instant sentAt);

        void recordOutputInTx(CallOutputBinding binding);

        /** Promotes a generation output binding after its raw message is terminally sealed. */
        void promoteGenerationOutputInTx(UUID answerVersionId);

        void recordOutcomeInTx(UUID callId, CallStatus status, Instant endedAt, String failureCode);

        List<LlmCallInput> readInputs(UUID callId);

        Optional<LlmCall> readCall(UUID callId);

        List<LlmMessage> readMessages(UUID callId);

        List<ObjectReference> readReferences(UUID answerVersionId);
    }

    /** Implemented by the generation output writer (R) inside its stream transaction. */
    interface OutputMessageStore {
        UUID openOutputMessageInTx(UUID answerVersionId);

        void appendChannelInTx(UUID messageId, String channel, String textAppend);

        void sealOutputMessageInTx(UUID messageId, String terminalState);
    }

    record Locator(String unitRef, Integer start, Integer end) { }

    record CitationRecord(UUID citationId, UUID answerVersionId, UUID materialId,
            UUID materialVersionId, UUID materialFileId, String titleSnapshot, String fileNameSnapshot,
            String courseTitleSnapshot, List<Locator> locators, String availability, Integer ordinal) {
        public QaViews.CitationView view() {
            return view(availability == null ? "UNKNOWN" : availability);
        }

        public QaViews.CitationView view(String currentAvailability) {
            List<QaViews.LocatorView> views = locators == null ? List.of() : locators.stream()
                    .map(locator -> new QaViews.LocatorView(locator.unitRef(), locator.start(),
                            locator.end()))
                    .toList();
            return new QaViews.CitationView(citationId, answerVersionId, materialId, materialVersionId,
                    materialFileId, titleSnapshot, fileNameSnapshot, courseTitleSnapshot, views,
                    currentAvailability, ordinal);
        }
    }

    record HistorySources(Set<UUID> versions, Set<ActiveCourseIdentity> publications) {
        public HistorySources {
            versions = Set.copyOf(versions);
            publications = Set.copyOf(publications);
        }
    }

    interface ContentReader {
        default Optional<ActiveCourseIdentity> practicePublication(UUID sessionId) {
            return Optional.empty();
        }

        List<CitationRecord> citationsByAnswer(UUID answerVersionId);

        /** All sent sources, including sources not cited by the answer. */
        List<CitationRecord> sentSources(UUID answerVersionId);

        /** Includes uncited evidence across all answers. No ordering is required for dependency checks. */
        default List<CitationRecord> sentSourcesForAnswers(List<UUID> answerVersionIds) {
            return answerVersionIds.stream().flatMap(id -> sentSources(id).stream()).toList();
        }

        List<SectionRef> sentCourseSources(List<UUID> answerVersionIds);

        default Set<UUID> sentVersionIds(List<UUID> ids) {
            Set<UUID> versions = new java.util.LinkedHashSet<>();
            for (var source : sentSourcesForAnswers(ids)) {
                if (source != null && source.materialVersionId() != null) {
                    versions.add(source.materialVersionId());
                }
            }
            return versions;
        }

        default HistorySources historySources(UUID sessionId, List<UUID> ids) {
            Set<ActiveCourseIdentity> publications = new java.util.HashSet<>();
            for (SectionRef ref : sentCourseSources(ids)) {
                publications.add(new ActiveCourseIdentity(ref.courseId(), ref.contentId(), ref.publicationEpoch()));
            }
            practicePublication(sessionId).ifPresent(publications::add);
            return new HistorySources(sentVersionIds(ids), publications);
        }

        /** Projects the source summaries for one snapshot in answer and source order. */
        default List<QaViews.CitationView> sourceSummaries(List<UUID> answerVersionIds) {
            return answerVersionIds.stream().flatMap(answerId -> sentSources(answerId).stream())
                    .map(CitationRecord::view).toList();
        }

        Optional<CitationRecord> citation(UUID citationId);

        List<CitationRecord> citationsByIds(Collection<UUID> citationIds);

        /** Authoritative original-channel read; implementations must explicitly supply both channels. */
        AnswerContent readAnswerContent(UUID answerVersionId);

        default Map<UUID, AnswerContent> contentByAnswer(List<UUID> ids) {
            Map<UUID, AnswerContent> result = new java.util.HashMap<>();
            ids.forEach(id -> result.put(id, readAnswerContent(id)));
            return result;
        }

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

    interface QuestionActivityReader {
        Optional<QuestionActivity> readByEventId(UUID eventId);
    }

    /** Shared messaging topology supplies the logical event destination and shard routing key. */
    interface ActivityRouter {
        String destination();

        String routingKey(UUID eventId);
    }

    record LockedQa(long historyRevision, long deleteRevision, UUID activeAnswerId) { }

    /** Unified read view bound to one delete revision and stream watermark (X02). */
    record ConsistentSnapshot(QaViews.SessionSnapshot snapshot, AccessStamp access, long throughSeq) {
        public ConsistentSnapshot {
            if (snapshot == null || access == null) {
                throw new IllegalArgumentException("A consistent snapshot requires snapshot and access");
            }
        }

        public ConsistentSnapshot(QaViews.SessionSnapshot snapshot, AccessStamp access) {
            this(snapshot, access, parseSeq(snapshot.throughSeq()));
        }

        public UUID ownerId() {
            return access.ownerId();
        }

        public long historyRevision() {
            return access.historyRevision();
        }

        public long deleteRevision() {
            return access.deleteRevision();
        }

        public long watermark() {
            return throughSeq;
        }

        private static long parseSeq(String value) {
            if (value == null || !value.matches("[0-9]{1,18}")) {
                throw new IllegalArgumentException("throughSeq must be a decimal string");
            }
            return Long.parseLong(value);
        }
    }

    /** Recovery confirmation returned by safe critical writes (X01). */
    record RecoveryReceipt(UUID operationId, RecoveryConfirmation confirmation) {
        public RecoveryReceipt {
            if (operationId == null || confirmation == null) {
                throw new IllegalArgumentException("A recovery receipt requires operationId and state");
            }
        }
    }

    interface QaMutationPort {
        long nextStreamSeqInTx(UUID sessionId);

        LockedQa lockForGeneration(UUID sessionId, UUID generationId, UUID answerVersionId);

        /** Locks the session, then checks the live owner, question and active answer of a model stage. */
        boolean lockStagePath(UUID sessionId, UUID ownerId, UUID questionId, UUID answerId);

        void validateOwnerAndPath(UUID sessionId, UUID generationId, UUID answerVersionId);

        /** Returns the session history revision after applying the terminal state. */
        long completeInTx(UUID generationId, UUID answerVersionId, String terminalState,
                String failureCode, Instant endedAt);
    }

    record StreamCursor(AccessStamp access, long throughSeq) { }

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

    }

    record GenerationSnapshot(UUID generationId, UUID sessionId, UUID actorId,
            UUID questionVersionId, UUID answerVersionId, List<MessageRef> orderedRefs,
            boolean requestedQueryRewriteEnabled, boolean effectiveQueryRewriteEnabled) {
        public GenerationSnapshot {
            orderedRefs = List.copyOf(orderedRefs);
        }
    }

    interface FrozenGenerationReader {
        Optional<GenerationSnapshot> findFrozenGeneration(UUID generationId);
    }

    interface QaReadPort {
        QaViews.SessionSnapshot readOwnedSnapshot(UUID actorId, UUID sessionId, UUID answerVersionId);

        AccessStamp authorizeSubscription(UUID actorId, UUID sessionId, UUID guardRef);

        FrozenPath readFrozenPath(UUID generationId, UUID sessionId, List<MessageRef> orderedRefs);

        FrozenPath readCurrentPath(UUID sessionId, List<MessageRef> orderedRefs);

        /** Reads the authorized stream position without loading message bodies. */
        StreamCursor readStreamCursor(UUID actorId, UUID sessionId);

        /** Reads snapshot and access stamp in one consistent view. */
        ConsistentSnapshot readConsistentSnapshot(UUID actorId, UUID sessionId, UUID answerVersionId);
    }

    record EvidenceBinding(String fingerprint, UUID questionVersionId, UUID answerVersionId,
            List<UUID> citationIds, List<UUID> relatedMaterialIds) { }

    interface FeedbackAuthorizer {
        boolean canReadEvidence(UUID feedbackId, UUID viewerId);
    }

    interface FeedbackEvidencePort {
        EvidenceBinding bindInTx(UUID feedbackId, UUID actorId, String targetType, UUID targetId);

        Optional<QaViews.OwnerFeedbackContext> ownerContext(UUID feedbackId, UUID ownerId);

        QaViews.ReadOnlyEvidence readFeedbackEvidence(UUID feedbackId, UUID viewerId);
    }

    interface MessageAttachmentView {
        Map<UUID, List<AttachmentRef>> read(UUID actorId, UUID sessionId, List<UUID> questionVersionIds);
    }
}
