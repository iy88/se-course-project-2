package io.github.iy88.project2.qa.stream;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.iy88.project2.qa.QaViews;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Public SSE event names and their client-visible payload projections. */
public final class StreamEvents {
    public static final String SYNC = "sync";
    public static final String SNAPSHOT = "snapshot";
    public static final String PATH_CHANGED = "path_changed";
    public static final String SOURCES = "sources";
    public static final String DELTA = "delta";
    public static final String COMPLETED = "completed";
    public static final String FAILED = "failed";
    public static final String QUERY_USAGE_UPDATED = "query_usage_updated";
    public static final String SESSION_DELETED = "session_deleted";
    public static final String SUBSCRIPTION_CLOSED = "subscription_closed";
    public static final String CHANNEL_CONTENT = "CONTENT";
    public static final String CHANNEL_THINKING = "THINKING";

    public enum Channel {
        CONTENT,
        THINKING;

        public String wireValue() {
            return name();
        }

        public static Channel from(String channel) {
            if (CHANNEL_CONTENT.equals(channel)) {
                return CONTENT;
            }
            if (CHANNEL_THINKING.equals(channel)) {
                return THINKING;
            }
            throw new IllegalArgumentException("Unknown delta channel: " + channel);
        }
    }

    private StreamEvents() {
    }

    /**
     * Source change before first content. sourceSummaries are actual sent evidence with stable
     * ordinals; finalCitations on Terminal remain the actual cited subset of this basis.
     */
    public record Sources(UUID answerVersionId, boolean basisChanged, List<UUID> addedVersionIds,
            List<UUID> removedVersionIds, List<QaViews.CitationView> sourceSummaries,
            List<QaViews.BasisReplacement> replaced, @JsonIgnore List<SectionRef> sections) {
        public Sources(UUID answerVersionId, boolean basisChanged, List<UUID> addedVersionIds,
                List<UUID> removedVersionIds, List<QaViews.CitationView> sourceSummaries,
                List<QaViews.BasisReplacement> replaced) {
            this(answerVersionId, basisChanged, addedVersionIds, removedVersionIds, sourceSummaries,
                    replaced, List.of());
        }

        @JsonProperty("hasCourseEvidence")
        public boolean hasCourseEvidence() {
            return !sections.isEmpty();
        }

        public Sources {
            sections = sections == null ? List.of() : List.copyOf(sections);
            addedVersionIds = addedVersionIds == null ? List.of() : List.copyOf(addedVersionIds);
            removedVersionIds = removedVersionIds == null ? List.of() : List.copyOf(removedVersionIds);
            sourceSummaries = sourceSummaries == null ? List.of() : List.copyOf(sourceSummaries);
            replaced = replaced == null ? List.of() : List.copyOf(replaced);
        }

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<QaViews.BasisReplacement> replaced() {
            return replaced;
        }
    }

    /** Incremental original text append fixed to answerVersionId, channel and textAppend. */
    public static final class Delta {
        private final UUID answerVersionId;
        private final String channel;
        private final String textAppend;

        public Delta(UUID answerVersionId, String channel, String textAppend) {
            if (answerVersionId == null) {
                throw new IllegalArgumentException("answerVersionId is required");
            }
            Channel.from(channel);
            if (textAppend == null) {
                throw new IllegalArgumentException("textAppend is required");
            }
            this.answerVersionId = answerVersionId;
            this.channel = channel;
            this.textAppend = textAppend;
        }

        public Delta(UUID answerVersionId, Channel channel, String textAppend) {
            this(answerVersionId, channel == null ? null : channel.name(), textAppend);
        }

        @JsonCreator
        public static Delta fromJson(@JsonProperty("answerVersionId") UUID answerVersionId,
                @JsonProperty("channel") String channel,
                @JsonProperty("textAppend") String textAppend) {
            return new Delta(answerVersionId, channel, textAppend);
        }

        @JsonProperty("answerVersionId")
        public UUID answerVersionId() {
            return answerVersionId;
        }

        @JsonProperty("channel")
        public String channel() {
            return channel;
        }

        @JsonProperty("textAppend")
        public String textAppend() {
            return textAppend;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Delta delta)) {
                return false;
            }
            return Objects.equals(answerVersionId, delta.answerVersionId)
                    && Objects.equals(channel, delta.channel)
                    && Objects.equals(textAppend, delta.textAppend);
        }

        @Override
        public int hashCode() {
            return Objects.hash(answerVersionId, channel, textAppend);
        }

        @Override
        public String toString() {
            return "Delta[answerVersionId=" + answerVersionId + ", channel=" + channel
                    + ", textAppendLength=" + textAppend.length() + "]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Terminal(UUID answerVersionId, String state, String historyRevision,
            List<QaViews.CitationView> finalCitations, QaViews.QueryTokenUsage queryTokenUsage,
            QaViews.ContextUsage contextUsage, String code, String message, Boolean retryable) {
        public Terminal {
            finalCitations = finalCitations == null ? List.of() : List.copyOf(finalCitations);
        }

        public static Terminal completed(UUID answerVersionId,
                List<QaViews.CitationView> finalCitations, QaViews.QueryTokenUsage queryTokenUsage,
                QaViews.ContextUsage contextUsage) {
            return new Terminal(answerVersionId, "COMPLETED", null, finalCitations,
                    queryTokenUsage, contextUsage, null, null, null);
        }

        public static Terminal failed(UUID answerVersionId,
                List<QaViews.CitationView> finalCitations, QaViews.QueryTokenUsage queryTokenUsage,
                QaViews.ContextUsage contextUsage, String code, String message, boolean retryable) {
            return new Terminal(answerVersionId, "FAILED", null, finalCitations,
                    queryTokenUsage, contextUsage, code, message, retryable);
        }

        // Only the session mutation knows the revision that includes this terminal.
        Terminal withHistoryRevision(long revision) {
            return new Terminal(answerVersionId, state, Long.toString(revision), finalCitations,
                    queryTokenUsage, contextUsage, code, message, retryable);
        }
    }

    public record QueryUsageUpdated(UUID answerVersionId, QaViews.QueryTokenUsage queryTokenUsage) { }

    /** Session deletion event payload; sequence is carried by the SSE id. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SessionDeleted(UUID sessionId, String historyRevision) {
        public SessionDeleted {
            if (sessionId == null) {
                throw new IllegalArgumentException("sessionId is required");
            }
        }

    }

    /** Connection-level close event without a sequence or private payload. */
    public record SubscriptionClosed() {
    }
}
