package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.search.embedding.ModelCallRepository.Position;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

public class ModelUsageService implements ModelUsagePort, ModelUsagePort.DailyAnalytics {
    private final ModelCallRepository repository;

    public ModelUsageService(ModelCallRepository repository) {
        this.repository = Objects.requireNonNull(repository);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AttemptPage read(Filter filter, String cursor, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Usage page limit must be positive");
        }
        Position position = decode(cursor);
        List<ModelCall> rows = repository.find(filter, position, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<ModelCall> page = hasMore ? rows.subList(0, limit) : rows;
        long total = repository.count(filter);
        String next = hasMore && !page.isEmpty() ? encode(page.getLast()) : null;
        return new AttemptPage(page.stream().map(ModelUsageService::attempt).toList(), total, next,
                repository.asOf());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Summary summarize(Filter filter) {
        Instant asOf = repository.asOf();
        return summarize(asOf, repository.all(filter));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SummaryWithDaily summarizeWithDaily(Filter filter) {
        Instant asOf = repository.asOf();
        List<ModelCall> rows = repository.all(filter);
        return new SummaryWithDaily(summarize(asOf, rows), dailyBuckets(filter, rows));
    }

    private static List<DailyBucket> dailyBuckets(Filter filter, List<ModelCall> rows) {
        Map<Instant, List<ModelCall>> byDay = new HashMap<>();
        for (ModelCall row : rows) {
            Instant day = row.startedAt().truncatedTo(ChronoUnit.DAYS);
            byDay.computeIfAbsent(day, ignored -> new ArrayList<>()).add(row);
        }

        List<DailyBucket> buckets = new ArrayList<>();
        Instant from = filter.from();
        while (from.isBefore(filter.to())) {
            Instant day = from.truncatedTo(ChronoUnit.DAYS);
            Instant nextDay = day.plus(1, ChronoUnit.DAYS);
            Instant to = nextDay.isBefore(filter.to()) ? nextDay : filter.to();
            buckets.add(new DailyBucket(from, to, totals(byDay.getOrDefault(day, List.of()))));
            from = to;
        }
        return List.copyOf(buckets);
    }

    private static Summary summarize(Instant asOf, List<ModelCall> rows) {
        Map<String, List<ModelCall>> groups = new TreeMap<>();
        for (ModelCall row : rows) {
            groups.computeIfAbsent(row.provider() + "\u0000" + row.model(), ignored -> new ArrayList<>()).add(row);
        }
        List<ModelTotals> byModel = new ArrayList<>();
        for (Map.Entry<String, List<ModelCall>> entry : groups.entrySet()) {
            List<ModelCall> calls = entry.getValue();
            String[] key = entry.getKey().split("\u0000", -1);
            byModel.add(new ModelTotals(key[0], key[1], totals(calls)));
        }
        return new Summary(asOf, totals(rows), List.copyOf(byModel));
    }

    private static UsageTotals totals(List<ModelCall> calls) {
        long prepared = 0;
        long sent = 0;
        long succeeded = 0;
        long failed = 0;
        long unknownOutcome = 0;
        long retried = 0;
        long unknownUsage = 0;
        long tokensIn = 0;
        long tokensOut = 0;
        long totalTokens = 0;
        boolean anyIn = false;
        boolean anyOut = false;
        boolean anyTotal = false;
        for (ModelCall call : calls) {
            if (call.outcome() == Outcome.PREPARED) {
                prepared++;
                continue;
            }
            sent++;
            switch (call.outcome()) {
                case SUCCEEDED -> succeeded++;
                case FAILED -> failed++;
                case UNKNOWN -> unknownOutcome++;
                default -> throw new IllegalStateException("Unexpected model call outcome");
            }
            if (call.retryOfCallId() != null) {
                retried++;
            }
            if (call.totalTokens() == null) {
                unknownUsage++;
            } else {
                totalTokens += call.totalTokens();
                anyTotal = true;
            }
            if (call.tokensIn() != null) {
                tokensIn += call.tokensIn();
                anyIn = true;
            }
            if (call.tokensOut() != null) {
                tokensOut += call.tokensOut();
                anyOut = true;
            }
        }
        return new UsageTotals(prepared, sent, succeeded, failed, unknownOutcome, retried,
                anyIn ? tokensIn : null, anyOut ? tokensOut : null, anyTotal ? totalTokens : null, unknownUsage);
    }

    private static Attempt attempt(ModelCall call) {
        return new Attempt(call.callId(), call.provider(), call.model(), call.operation(), call.purpose(),
                call.startedAt(), call.outcome(), call.latencyMs(), call.inputCount(), call.dimensions(),
                call.tokensIn(), call.tokensOut(), call.totalTokens(), call.providerRequestId(), call.errorCode(),
                call.retryOfCallId());
    }

    private static String encode(ModelCall call) {
        String value = call.startedAt() + "|" + call.callId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Position decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = value.split("\\|", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException("Invalid usage cursor");
            }
            return new Position(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("Invalid usage cursor", failure);
        }
    }
}
