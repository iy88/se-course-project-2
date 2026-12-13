package io.github.iy88.project2.modelusage;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** ST-06 and ST-07 read the authoritative model attempt facts owned by the search slice. */
@Service
public class ModelUsageQueries {
    private static final int MAX_PAGE = 100;
    // The port exposes a cursor, not an offset; refuse deep pages instead of walking the whole history.
    private static final int MAX_OFFSET = 10_000;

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
        ModelUsagePort.DailyAnalytics analytics = daily.getIfAvailable();
        if (analytics == null) {
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_USAGE_UNAVAILABLE",
                    "Model usage is temporarily unavailable.");
        }
        return analytics.summarizeWithDaily(window.filter());
    }

    /** The port pages by cursor; the published API pages by number, so a bounded window is walked. */
    public Attempts attempts(Window window, Integer page, Integer size) {
        int number = page == null ? 1 : page;
        int limit = limits.resolve(size);
        if (number < 1) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid page or size.");
        }
        long offset = ((long) number - 1) * limit;
        if (offset > MAX_OFFSET) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Page is too deep.");
        }
        ModelUsagePort.AttemptPage first = port().read(window.filter(), null, limit);
        long total = first.total();
        Instant asOf = first.asOf();
        if (offset >= total) {
            return new Attempts(List.of(), number, limit, total, false, asOf);
        }
        List<ModelUsagePort.Attempt> collected = new ArrayList<>(first.items());
        String cursor = first.nextCursor();
        while (collected.size() < offset + limit && cursor != null) {
            int batch = (int) Math.min(MAX_PAGE, offset + limit - collected.size());
            ModelUsagePort.AttemptPage chunk = port().read(window.filter(), cursor, batch);
            if (chunk.items().isEmpty()) {
                break;
            }
            collected.addAll(chunk.items());
            cursor = chunk.nextCursor();
        }
        int from = (int) Math.min(offset, collected.size());
        int to = (int) Math.min(offset + limit, collected.size());
        boolean hasNext = offset + limit < total;
        return new Attempts(collected.subList(from, to), number, limit, total, hasNext, asOf);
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
