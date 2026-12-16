package io.github.iy88.project2.modelusage;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** ST-06 and ST-07 read the authoritative model attempt facts owned by the search slice. */
@Service
public class ModelUsageQueries {
    private static final Duration MAX_DAILY_WINDOW = Duration.ofDays(31);

    private final ObjectProvider<ModelUsagePort> usage;
    private final ObjectProvider<ModelUsagePort.DailyAnalytics> daily;
    private final PaginationLimits limits;

    public ModelUsageQueries(ObjectProvider<ModelUsagePort> usage,
            ObjectProvider<ModelUsagePort.DailyAnalytics> daily, PaginationLimits limits) {
        this.usage = usage;
        this.daily = daily;
        this.limits = limits;
    }

    public ModelUsagePort.Summary summary(Window window) {
        return port().summarize(window.filter());
    }

    public ModelUsagePort.SummaryWithDaily summaryWithDaily(Window window) {
        ModelUsagePort.Filter filter = window.filter();
        if (Duration.between(filter.from(), filter.to()).compareTo(MAX_DAILY_WINDOW) > 0) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "Daily usage supports at most 31 days.");
        }
        ModelUsagePort.DailyAnalytics analytics = daily.getIfAvailable();
        if (analytics == null) {
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_USAGE_UNAVAILABLE",
                    "Model usage is temporarily unavailable.");
        }
        return analytics.summarizeWithDaily(filter);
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
        ModelUsagePort.AttemptPage result = port().read(window.filter(), number, limit);
        return new Attempts(result.items(), number, limit, result.total(), result.hasNext(), result.asOf());
    }

    private ModelUsagePort port() {
        ModelUsagePort value = usage.getIfAvailable();
        if (value == null) {
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_USAGE_UNAVAILABLE",
                    "Model usage is temporarily unavailable.");
        }
        return value;
    }

    public record Window(ModelUsagePort.Filter filter) {
        public static Window of(Instant from, Instant to, String model, String purpose, String outcome) {
            if (from == null || to == null || !from.isBefore(to)) {
                throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid time window.");
            }
            return new Window(new ModelUsagePort.Filter(from, to, blank(model), purpose(purpose), outcome(outcome)));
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

    public record Attempts(List<ModelUsagePort.Attempt> items, int page, int size, long total, boolean hasNext,
            Instant asOf) {
    }
}
