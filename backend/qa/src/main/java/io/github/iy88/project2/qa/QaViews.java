package io.github.iy88.project2.qa;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire projections owned by the QA session slice. */
public final class QaViews {
    private QaViews() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TitleSnapshots(String courseTitle, String sectionTitle, String materialTitle) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OriginView(String type, UUID courseId, UUID sectionId, UUID materialVersionId,
            TitleSnapshots titleSnapshots) { }

    public record AttachmentView(UUID attachmentId, String filename, String mediaType, long sizeBytes,
            Instant expiresAt, String availability) { }

    public record PartView(UUID partId, String kind, String markdown, List<UUID> citationIds) {
        public PartView {
            citationIds = citationIds == null ? List.of() : List.copyOf(citationIds);
        }
    }

    public record QueryTokenUsage(Long inputTokens, Long outputTokens, Long cacheHitInputTokens,
            String inputStatus, String outputStatus, String cacheHitStatus) {
        public static QueryTokenUsage unknown() {
            return new QueryTokenUsage(null, null, null, "UNKNOWN", "UNKNOWN", "UNKNOWN");
        }
    }

    public record RequestedGenerationOptionsView(boolean queryRewriteEnabled, String thinkingLevel) { }

    public record EffectiveGenerationOptionsView(boolean queryRewriteEnabled, String thinkingLevel) { }

    public record GenerationOptionsView(RequestedGenerationOptionsView requested,
            EffectiveGenerationOptionsView effective, String version) {
        public GenerationOptionsView {
            if (requested == null || effective == null || version == null || version.isBlank()) {
                throw new IllegalArgumentException("generation options view is incomplete");
            }
        }
    }

    public record GenerationCapabilitiesView(boolean queryRewriteEnabledSupported,
            boolean queryRewriteEnabledDefault, List<String> supportedThinkingLevels,
            String defaultThinkingLevel, String optionsVersion) {
        public GenerationCapabilitiesView {
            supportedThinkingLevels = supportedThinkingLevels == null ? List.of()
                    : List.copyOf(supportedThinkingLevels);
            if (defaultThinkingLevel == null || defaultThinkingLevel.isBlank()
                    || optionsVersion == null || optionsVersion.isBlank()) {
                throw new IllegalArgumentException("generation option capabilities are incomplete");
            }
        }
    }

    public interface MessageView {
        UUID messageId();

        UUID parentMessageId();

        String role();
    }

    public record UserMessageView(UUID messageId, UUID parentMessageId, String role, String text,
            List<AttachmentView> attachments, Instant createdAt) implements MessageView {
        public UserMessageView(UUID messageId, UUID parentMessageId, String text,
                List<AttachmentView> attachments, Instant createdAt) {
            this(messageId, parentMessageId, "USER", text, List.copyOf(attachments), createdAt);
        }
    }

    public record AssistantMessageView(UUID messageId, UUID parentMessageId, String role, String status,
            List<PartView> parts, QueryTokenUsage queryTokenUsage, Instant createdAt, Instant endedAt,
            String failureCode, GenerationOptionsView generationOptions) implements MessageView {
        public AssistantMessageView(UUID messageId, UUID parentMessageId, String role, String status,
                List<PartView> parts, QueryTokenUsage queryTokenUsage, Instant createdAt, Instant endedAt,
                String failureCode) {
            this(messageId, parentMessageId, role, status, parts, queryTokenUsage, createdAt, endedAt,
                    failureCode, null);
        }

        public AssistantMessageView(UUID messageId, UUID parentMessageId, String status,
                List<PartView> parts, QueryTokenUsage queryTokenUsage, Instant createdAt, Instant endedAt,
                String failureCode) {
            this(messageId, parentMessageId, "ASSISTANT", status, List.copyOf(parts), queryTokenUsage,
                    createdAt, endedAt, failureCode, null);
        }
    }

    public record ActiveGenerationView(UUID answerVersionId, String state) { }

    public record SiblingNavigation(UUID messageId, List<UUID> siblingIds, int selectedIndex,
            List<UUID> siblingAnswerIds) {
        public SiblingNavigation(UUID messageId, List<UUID> siblingIds, int selectedIndex) {
            this(messageId, List.copyOf(siblingIds), selectedIndex, List.of());
        }

        public SiblingNavigation {
            siblingIds = List.copyOf(siblingIds);
            siblingAnswerIds = siblingAnswerIds == null ? List.of()
                    : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(siblingAnswerIds));
        }
    }

    public record LocatorView(String unitRef, Integer start, Integer end) { }

    public record CitationView(UUID citationId, UUID answerVersionId, UUID materialId,
            UUID materialVersionId, UUID materialFileId, String titleSnapshot, String fileNameSnapshot,
            String courseTitleSnapshot, List<LocatorView> locators, String availability,
            Integer ordinal) {
        public CitationView(UUID citationId, UUID answerVersionId, UUID materialId,
                UUID materialVersionId, UUID materialFileId, String titleSnapshot,
                String fileNameSnapshot, String courseTitleSnapshot, List<LocatorView> locators,
                String availability) {
            this(citationId, answerVersionId, materialId, materialVersionId, materialFileId,
                    titleSnapshot, fileNameSnapshot, courseTitleSnapshot, locators, availability, null);
        }

        public CitationView {
            locators = locators == null ? List.of() : List.copyOf(locators);
        }
    }

    public record ContextUsage(Long usedInputTokens, Long contextLimitTokens,
            Long effectiveInputLimitTokens, Long remainingInputTokens, Long maxOutputTokens,
            String countKind) {
        public static ContextUsage unavailable() {
            return new ContextUsage(null, null, null, null, null, "UNAVAILABLE");
        }
    }

    public record SessionSnapshot(UUID sessionId, OriginView origin, String historyRevision,
            String throughSeq, UUID tailAnswerVersionId, ActiveGenerationView activeGeneration,
            Instant archivedAt, String archiveReason, List<MessageView> messages,
            List<CitationView> sourceSummaries, ContextUsage contextUsage,
            List<SiblingNavigation> siblings, GenerationCapabilitiesView generationOptionsCapabilities) {
        public SessionSnapshot(UUID sessionId, OriginView origin, String historyRevision,
                String throughSeq, UUID tailAnswerVersionId, ActiveGenerationView activeGeneration,
                Instant archivedAt, String archiveReason, List<MessageView> messages,
                List<CitationView> sourceSummaries, ContextUsage contextUsage,
                List<SiblingNavigation> siblings) {
            this(sessionId, origin, historyRevision, throughSeq, tailAnswerVersionId, activeGeneration,
                    archivedAt, archiveReason, messages, sourceSummaries, contextUsage, siblings, null);
        }
    }

    public record SessionListItem(UUID sessionId, String title, OriginView origin,
            Instant lastActivityAt, ActiveGenerationView activeGeneration, Instant archivedAt) { }

    public record SessionPage(List<SessionListItem> items, int page, int size, long total) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GenerationAccepted(UUID questionVersionId, UUID answerVersionId, String historyRevision,
            UUID requestId, String sync, String streamUrl, SessionSnapshot snapshot,
            GenerationOptionsView generationOptions) {
        public GenerationAccepted(UUID questionVersionId, UUID answerVersionId, String historyRevision,
                UUID requestId, String sync, String streamUrl, SessionSnapshot snapshot) {
            this(questionVersionId, answerVersionId, historyRevision, requestId, sync, streamUrl,
                    snapshot, null);
        }
    }

    public record ReadOnlyEvidence(boolean contentAuthorized, int evidenceCount,
            UUID questionVersionId, UUID answerVersionId, List<UUID> citationIds, String questionText,
            String answerText, List<CitationView> citations) {
        public ReadOnlyEvidence {
            citationIds = List.copyOf(citationIds);
            citations = List.copyOf(citations);
        }
    }
}
