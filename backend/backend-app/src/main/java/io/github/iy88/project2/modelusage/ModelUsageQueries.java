package io.github.iy88.project2.modelusage;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

import java.time.Duration;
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
    private static final Duration MAX_DAILY_WINDOW = Duration.ofDays(31);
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
        long targetEnd = offset + limit;
        List<ModelUsagePort.Attempt> collected = new ArrayList<>(Math.min(limit, first.items().size()));
        ModelUsagePort.AttemptPage chunk = first;
        long position = 0;
        while (true) {
            List<ModelUsagePort.Attempt> items = chunk.items();
            long chunkEnd = position + items.size();
            long sliceFrom = Math.max(offset, position);
            long sliceTo = Math.min(targetEnd, chunkEnd);
            if (sliceFrom < sliceTo) {
                collected.addAll(items.subList((int) (sliceFrom - position), (int) (sliceTo - position)));
            }
            position = chunkEnd;
            String nextCursor = chunk.nextCursor();
            if (collected.size() >= limit || nextCursor == null) {
                break;
            }
            long remaining = targetEnd - position;
            int batch = (int) Math.min(MAX_PAGE, Math.max(1, remaining));
            chunk = port().read(window.filter(), nextCursor, batch);
            if (chunk.items().isEmpty()) {
                break;
            }
        }
        long nextOffset = offset + limit;
        boolean hasNext = nextOffset < total && nextOffset <= MAX_OFFSET;
        return new Attempts(List.copyOf(collected), number, limit, total, hasNext, asOf);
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
