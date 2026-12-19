package io.github.iy88.project2.qa.stream;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.iy88.project2.qa.QaViews;

import java.util.List;
import java.util.UUID;

/** Public SSE event names and their client-visible payload projections. */
public final class StreamEvents {
    public static final String SNAPSHOT = "snapshot";
    public static final String PATH_CHANGED = "path_changed";
    public static final String SOURCES = "sources";
    public static final String DELTA = "delta";
    public static final String COMPLETED = "completed";
    public static final String FAILED = "failed";
    public static final String QUERY_USAGE_UPDATED = "query_usage_updated";
    public static final String SESSION_DELETED = "session_deleted";
    public static final String SUBSCRIPTION_CLOSED = "subscription_closed";

    private StreamEvents() {
    }

    public record Sources(UUID answerVersionId, boolean basisChanged, List<UUID> addedVersionIds,
            List<UUID> removedVersionIds, List<QaViews.CitationView> sourceSummaries) {
        public Sources {
            addedVersionIds = addedVersionIds == null ? List.of() : List.copyOf(addedVersionIds);
            removedVersionIds = removedVersionIds == null ? List.of() : List.copyOf(removedVersionIds);
            sourceSummaries = sourceSummaries == null ? List.of() : List.copyOf(sourceSummaries);
        }
    }

    public record Delta(UUID answerVersionId, UUID partId, String kind, String markdownAppend,
            List<UUID> citationIds) {
        public Delta {
            citationIds = citationIds == null ? List.of() : List.copyOf(citationIds);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Terminal(UUID answerVersionId, String state, String historyRevision,
            List<QaViews.CitationView> finalCitations, QaViews.QueryTokenUsage queryTokenUsage,
            QaViews.ContextUsage contextUsage, String code, String message, Boolean retryable) {
        public Terminal {
            finalCitations = finalCitations == null ? List.of() : List.copyOf(finalCitations);
        }

        public static Terminal completed(UUID answerVersionId, String historyRevision,
                List<QaViews.CitationView> finalCitations, QaViews.QueryTokenUsage queryTokenUsage,
                QaViews.ContextUsage contextUsage) {
            return new Terminal(answerVersionId, "COMPLETED", historyRevision, finalCitations,
                    queryTokenUsage, contextUsage, null, null, null);
        }

        public static Terminal failed(UUID answerVersionId, String historyRevision,
                List<QaViews.CitationView> finalCitations, QaViews.QueryTokenUsage queryTokenUsage,
                QaViews.ContextUsage contextUsage, String code, String message, boolean retryable) {
            return new Terminal(answerVersionId, "FAILED", historyRevision, finalCitations,
                    queryTokenUsage, contextUsage, code, message, retryable);
        }
    }

    public record QueryUsageUpdated(UUID answerVersionId, QaViews.QueryTokenUsage queryTokenUsage) { }
}
