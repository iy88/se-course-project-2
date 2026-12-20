package io.github.iy88.project2.modelusage;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** ST-06 and ST-07 read the authoritative model attempt facts owned by the search slice. */
@Service
public class ModelUsageQueries {
    private final ModelUsagePort usage;
    private final ModelUsagePort.DailyAnalytics daily;
    private final PaginationLimits limits;
    private final Optional<UsageFacts> extended;

    public ModelUsageQueries(ModelUsagePort usage, ModelUsagePort.DailyAnalytics daily, PaginationLimits limits) {
        this(usage, daily, limits, Optional.empty());
    }

    @Autowired
    ModelUsageQueries(ModelUsagePort usage, ModelUsagePort.DailyAnalytics daily, PaginationLimits limits,
            Optional<UsageFacts> extended) {
        this.extended = extended;
        this.usage = usage;
        this.daily = daily;
        this.limits = limits;
    }

    UsageFacts.Snapshot summary(Window window, boolean includeDaily) {
        ModelUsagePort.Filter filter = window.filter();
        if (includeDaily && Duration.between(filter.from(), filter.to()).compareTo(ModelUsagePort.MAX_DAILY_WINDOW) > 0) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "Daily usage supports at most 31 days.");
        }
        if (extended.isPresent()) {
            return extended.get().summarize(window, includeDaily);
        }
        window.requireLegacySupport();
        if (includeDaily) {
            var snapshot = daily.summarizeWithDaily(filter);
            return UsageFacts.Snapshot.legacy(snapshot.summary(), snapshot.daily());
        }
        return UsageFacts.Snapshot.legacy(usage.summarize(filter), List.of());
    }

    /** The HTTP page and size delegate to one bounded provider read. */
    public Attempts attempts(Window window, Integer page, Integer size) {
        int number = page == null ? 1 : page;
        int limit = limits.resolve(size);
        if (number < 1) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid page or size.");
        }
        long offset = ((long) number - 1) * limit;
        if (offset > ModelUsagePort.MAX_PAGE_OFFSET) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Page is too deep.");
        }
        UsageFacts.Page result = extended.map(source -> source.read(window, number, limit))
                .orElseGet(() -> readLegacy(window, number, limit));
        return new Attempts(result.items(), number, limit, result.total(), result.hasNext(), result.asOf());
    }

    private UsageFacts.Page readLegacy(Window window, int number, int limit) {
        window.requireLegacySupport();
        var page = usage.read(window.filter(), number, limit);
        return new UsageFacts.Page(page.items().stream().map(UsageFacts.Attempt::legacy).toList(), page.total(),
                page.hasNext(), page.asOf());
    }

    public record Window(ModelUsagePort.Filter filter, String qaPurpose) {
        private static final Set<String> QA_PURPOSES = Set.of("QA_PLAN", "QA_QUERY", "QA_RERANK", "QA_GENERATION");

        void requireLegacySupport() {
            if (qaPurpose != null) {
                throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "STATISTICS_UNAVAILABLE",
                        "Question usage facts are unavailable.");
            }
        }

        public static Window of(Instant from, Instant to, String provider, String model, String purpose,
                String outcome) {
            if (from == null || to == null || !from.isBefore(to)) {
                throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid time window.");
            }
            String requested = purpose == null ? "" : purpose.strip().toUpperCase(Locale.ROOT);
            String qa = QA_PURPOSES.contains(requested) ? requested : null;
            return new Window(new ModelUsagePort.Filter(from, to, blank(provider), blank(model),
                    qa == null ? purpose(requested) : null, outcome(outcome)), qa);
        }

        /** Model-only callers keep exact model ID filtering across all providers. */
        public static Window of(Instant from, Instant to, String model, String purpose, String outcome) {
            return of(from, to, null, model, purpose, outcome);
        }

        private static String blank(String value) {
            return value == null || value.isBlank() ? null : value.strip();
        }

        private static ModelUsagePort.Purpose purpose(String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            try {
                return ModelUsagePort.Purpose.valueOf(value.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException invalid) {
                throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid purpose.");
            }
        }

        private static ModelUsagePort.Outcome outcome(String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            try {
                return ModelUsagePort.Outcome.valueOf(value.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException invalid) {
                throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid outcome.");
            }
        }
    }

    public record Attempts(List<UsageFacts.Attempt> items, int page, int size, long total, boolean hasNext,
            Instant asOf) {
    }
}
