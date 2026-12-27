package io.github.iy88.project2.qa;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Wire projections owned by the QA session slice. */
public final class QaViews {
    private QaViews() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TitleSnapshots(String courseTitle, String sectionTitle, String materialTitle) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OriginView(String type, UUID courseId, UUID sectionId, UUID materialVersionId,
            TitleSnapshots titleSnapshots, UUID practiceVersionId, Integer questionIndex) {
        public OriginView(String type, UUID courseId, UUID sectionId, UUID materialVersionId,
                TitleSnapshots titleSnapshots) {
            this(type, courseId, sectionId, materialVersionId, titleSnapshots, null, null);
        }
    }

    public record AttachmentView(UUID attachmentId, String filename, String mediaType, long sizeBytes,
            Instant expiresAt, String availability) { }

    public record QueryTokenUsage(Long inputTokens, Long outputTokens, Long cacheHitInputTokens,
            String inputStatus, String outputStatus, String cacheHitStatus) {
        public QueryTokenUsage terminal() {
            return new QueryTokenUsage(inputTokens, outputTokens, cacheHitInputTokens,
                    settled(inputStatus), settled(outputStatus), settled(cacheHitStatus));
        }

        private static String settled(String status) {
            return "PENDING".equals(status) ? "UNKNOWN" : status;
        }

        public static QueryTokenUsage unknown() {
            return new QueryTokenUsage(null, null, null, "UNKNOWN", "UNKNOWN", "UNKNOWN");
        }
    }

    public record RequestedGenerationOptionsView(boolean queryRewriteEnabled, String thinkingLevel) {
        public RequestedGenerationOptionsView {
            if (thinkingLevel != null) {
                QaGenerationOptions.ThinkingLevel.valueOf(thinkingLevel);
            }
        }
    }

    public record EffectiveGenerationOptionsView(boolean queryRewriteEnabled, String thinkingLevel) {
        public EffectiveGenerationOptionsView {
            QaGenerationOptions.ThinkingLevel.valueOf(Objects.requireNonNull(thinkingLevel, "thinkingLevel"));
        }
    }

    public record GenerationOptionsView(RequestedGenerationOptionsView requested,
            EffectiveGenerationOptionsView effective, String version) {
        public GenerationOptionsView {
            if (requested == null || effective == null) {
                throw new IllegalArgumentException("generation options view is incomplete");
            }
            QaGenerationOptions.requireCurrentVersion(version);
        }
    }

    public record GenerationCapabilitiesView(boolean queryRewriteEnabledSupported,
            boolean queryRewriteEnabledDefault, List<String> supportedThinkingLevels,
            String defaultThinkingLevel, String optionsVersion) {
        public GenerationCapabilitiesView {
            supportedThinkingLevels = supportedThinkingLevels == null ? List.of()
                    : List.copyOf(supportedThinkingLevels);
            supportedThinkingLevels.forEach(QaGenerationOptions.ThinkingLevel::valueOf);
            QaGenerationOptions.ThinkingLevel.valueOf(Objects.requireNonNull(defaultThinkingLevel,
                    "defaultThinkingLevel"));
            QaGenerationOptions.requireCurrentVersion(optionsVersion);
        }
    }

    public interface MessageView {
        UUID messageId();

        UUID parentMessageId();

        String role();
    }

    public record UserMessageView(UUID messageId, UUID parentMessageId, String role, String text,
            List<AttachmentView> attachments, Instant createdAt) implements MessageView {
        public UserMessageView {
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }
    }

    /** Assistant snapshot projection carrying the single stored thinking and content channels. */
    public static final class AssistantMessageView implements MessageView {
        private final UUID messageId;
        private final UUID parentMessageId;
        private final String role;
        private final String status;
        private final String thinking;
        private final String content;
        private final QueryTokenUsage queryTokenUsage;
        private final Instant createdAt;
        private final Instant endedAt;
        private final String failureCode;
        private final GenerationOptionsView generationOptions;
        private final Boolean hasCourseEvidence;

        public AssistantMessageView(UUID messageId, UUID parentMessageId, String role,
                String status, String thinking, String content, QueryTokenUsage queryTokenUsage,
                Instant createdAt, Instant endedAt, String failureCode,
                GenerationOptionsView generationOptions) {
            this(messageId, parentMessageId, role, status, thinking, content, queryTokenUsage,
                    createdAt, endedAt, failureCode, generationOptions, null);
        }

        public AssistantMessageView(UUID messageId, UUID parentMessageId, String role,
                String status, String thinking, String content, QueryTokenUsage queryTokenUsage,
                Instant createdAt, Instant endedAt, String failureCode,
                GenerationOptionsView generationOptions, Boolean hasCourseEvidence) {
            this.hasCourseEvidence = hasCourseEvidence;
            this.messageId = messageId;
            this.parentMessageId = parentMessageId;
            this.role = role == null || role.isBlank() ? "ASSISTANT" : role;
            this.status = status;
            this.thinking = thinking == null || thinking.isEmpty() ? null : thinking;
            this.content = content == null ? "" : content;
            this.queryTokenUsage = queryTokenUsage;
            this.createdAt = createdAt;
            this.endedAt = endedAt;
            this.failureCode = failureCode;
            this.generationOptions = generationOptions;
        }

        @Override
        @JsonProperty("messageId")
        public UUID messageId() {
            return messageId;
        }

        @Override
        @JsonProperty("parentMessageId")
        public UUID parentMessageId() {
            return parentMessageId;
        }

        @Override
        @JsonProperty("role")
        public String role() {
            return role;
        }

        @JsonProperty("hasCourseEvidence")
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public Boolean hasCourseEvidence() {
            return hasCourseEvidence;
        }

        @JsonProperty("status")
        public String status() {
            return status;
        }

        @JsonProperty("thinking")
        public String thinking() {
            return thinking;
        }

        @JsonProperty("content")
        public String content() {
            return content;
        }

        @JsonProperty("queryTokenUsage")
        public QueryTokenUsage queryTokenUsage() {
            return queryTokenUsage;
        }

        @JsonProperty("createdAt")
        public Instant createdAt() {
            return createdAt;
        }

        @JsonProperty("endedAt")
        public Instant endedAt() {
            return endedAt;
        }

        @JsonProperty("failureCode")
        public String failureCode() {
            return failureCode;
        }

        @JsonProperty("generationOptions")
        public GenerationOptionsView generationOptions() {
            return generationOptions;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof AssistantMessageView view)) {
                return false;
            }
            return Objects.equals(messageId, view.messageId)
                    && Objects.equals(parentMessageId, view.parentMessageId)
                    && Objects.equals(role, view.role) && Objects.equals(status, view.status)
                    && Objects.equals(thinking, view.thinking)
                    && Objects.equals(content, view.content)
                    && Objects.equals(queryTokenUsage, view.queryTokenUsage)
                    && Objects.equals(createdAt, view.createdAt)
                    && Objects.equals(endedAt, view.endedAt)
                    && Objects.equals(failureCode, view.failureCode)
                    && Objects.equals(generationOptions, view.generationOptions)
                    && Objects.equals(hasCourseEvidence, view.hasCourseEvidence);
        }

        @Override
        public int hashCode() {
            return Objects.hash(messageId, parentMessageId, role, status, thinking, content,
                    queryTokenUsage, createdAt, endedAt, failureCode, generationOptions, hasCourseEvidence);
        }
    }

    public record ActiveGenerationView(UUID answerVersionId, String state) { }

    public record SiblingNavigation(UUID messageId, List<UUID> siblingIds, int selectedIndex,
            List<UUID> siblingAnswerIds) {
        public SiblingNavigation {
            siblingIds = List.copyOf(siblingIds);
            siblingAnswerIds = siblingAnswerIds == null ? List.of()
                    : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(siblingAnswerIds));
        }
    }

    public record OwnerFeedbackContext(UUID sessionId, TitleSnapshots origin, UUID questionVersionId,
            String question, UUID answerVersionId, int answerVersion, List<CitationView> citations) { }

    public record LocatorView(String unitRef, Integer start, Integer end) { }

    public record CitationView(UUID citationId, UUID answerVersionId, UUID materialId,
            UUID materialVersionId, UUID materialFileId, String titleSnapshot, String fileNameSnapshot,
            String courseTitleSnapshot, List<LocatorView> locators, String availability,
            Integer ordinal) {
        public CitationView {
            locators = locators == null ? List.of() : List.copyOf(locators);
        }
    }

    public record ContextUsage(Long usedInputTokens, Long contextLimitTokens,
            Long effectiveInputLimitTokens, Long remainingInputTokens, Long maxOutputTokens,
            String countKind, @JsonInclude(JsonInclude.Include.NON_NULL) Long nonThinkingInputLimitTokens) {
        public ContextUsage(Long usedInputTokens, Long contextLimitTokens,
                Long effectiveInputLimitTokens, Long remainingInputTokens, Long maxOutputTokens,
                String countKind) {
            this(usedInputTokens, contextLimitTokens, effectiveInputLimitTokens, remainingInputTokens,
                    maxOutputTokens, countKind, null);
        }

        public static ContextUsage unavailable() {
            return new ContextUsage(null, null, null, null, null, "UNAVAILABLE");
        }
    }

    public record SessionSnapshot(UUID sessionId, OriginView origin, String historyRevision,
            String throughSeq, UUID tailAnswerVersionId, ActiveGenerationView activeGeneration,
            Instant archivedAt, String archiveReason, List<MessageView> messages,
            List<CitationView> sourceSummaries, ContextUsage contextUsage,
            List<SiblingNavigation> siblings, GenerationCapabilitiesView generationOptionsCapabilities,
            UUID recoveryOperationId, String recoveryConfirmation,
            @JsonInclude(JsonInclude.Include.NON_NULL) String generatedTitle) {
        public SessionSnapshot(UUID sessionId, OriginView origin, String historyRevision,
            String throughSeq, UUID tailAnswerVersionId, ActiveGenerationView activeGeneration,
            Instant archivedAt, String archiveReason, List<MessageView> messages,
            List<CitationView> sourceSummaries, ContextUsage contextUsage,
            List<SiblingNavigation> siblings, GenerationCapabilitiesView generationOptionsCapabilities,
            UUID recoveryOperationId, String recoveryConfirmation) {
            this(sessionId, origin, historyRevision, throughSeq, tailAnswerVersionId, activeGeneration,
                    archivedAt, archiveReason, messages, sourceSummaries, contextUsage, siblings,
                    generationOptionsCapabilities, recoveryOperationId, recoveryConfirmation, null);
        }

        public SessionSnapshot withConfirmation(String confirmation) {
            return new SessionSnapshot(sessionId, origin, historyRevision, throughSeq, tailAnswerVersionId,
                    activeGeneration, archivedAt, archiveReason, messages, sourceSummaries, contextUsage,
                    siblings, generationOptionsCapabilities, recoveryOperationId, confirmation, generatedTitle);
        }

        public SessionSnapshot {
            if (recoveryConfirmation != null && !"CONFIRMED".equals(recoveryConfirmation)
                    && !"PENDING".equals(recoveryConfirmation)) {
                throw new IllegalArgumentException(
                        "recoveryConfirmation must be CONFIRMED or PENDING");
            }
        }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        public UUID recoveryOperationId() {
            return recoveryOperationId;
        }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        public String recoveryConfirmation() {
            return recoveryConfirmation;
        }
    }

    public record SessionListItem(UUID sessionId, String title, OriginView origin,
            Instant lastActivityAt, ActiveGenerationView activeGeneration, Instant archivedAt) { }

    public record SessionPage(List<SessionListItem> items, int page, int size, long total) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GenerationAccepted(UUID questionVersionId, UUID answerVersionId, String historyRevision,
            UUID requestId, String sync, String streamUrl, SessionSnapshot snapshot,
            GenerationOptionsView generationOptions) {
    }

    public record ReadOnlyEvidence(boolean contentAuthorized, int evidenceCount,
            UUID questionVersionId, UUID answerVersionId, List<UUID> citationIds, String questionText,
            String content, List<CitationView> citations) {
        public ReadOnlyEvidence {
            citationIds = citationIds == null ? List.of() : List.copyOf(citationIds);
            citations = citations == null ? List.of() : List.copyOf(citations);
        }

    }

    /** One replaced source version relative to the previous complete selected answer. */
    public record BasisReplacement(UUID materialId, UUID previousVersionId, UUID currentVersionId) {
        public BasisReplacement {
            if (previousVersionId == null || currentVersionId == null) {
                throw new IllegalArgumentException("A replacement requires both version IDs");
            }
        }
    }
}
