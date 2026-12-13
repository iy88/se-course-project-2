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

    private final ObjectProvider<ModelUsagePort> usage;
    private final PaginationLimits limits;

    public ModelUsageQueries(ObjectProvider<ModelUsagePort> usage, PaginationLimits limits) {
        this.usage = usage;
        this.limits = limits;
    }

    public ModelUsagePort.Summary summary(Window window) {
        return port().summarize(window.filter());
    }

    /** The port pages by cursor; the published API pages by number, so a bounded window is walked. */
    public Attempts attempts(Window window, Integer page, Integer size) {
        int number = page == null ? 1 : page;
        int limit = limits.resolve(size);
        if (number < 1) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid page or size.");
        }
        int skip = (number - 1) * limit;
        List<ModelUsagePort.Attempt> collected = new ArrayList<>();
        String cursor = null;
        long total = 0;
        Instant asOf = null;
        while (collected.size() < skip + limit) {
            int batch = Math.min(MAX_PAGE, skip + limit - collected.size());
            ModelUsagePort.AttemptPage chunk = port().read(window.filter(), cursor, batch);
            total = chunk.total();
            asOf = chunk.asOf();
            collected.addAll(chunk.items());
            cursor = chunk.nextCursor();
            if (cursor == null || chunk.items().isEmpty()) {
                break;
            }
        }
        int from = Math.min(skip, collected.size());
        int to = Math.min(skip + limit, collected.size());
        boolean hasNext = (long) number * limit < total;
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
