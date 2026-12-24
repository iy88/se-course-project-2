package io.github.iy88.project2.model;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** One PostgreSQL FILTER aggregate keeps both time ranges on the same attempt snapshot. */
public class AdminUsageReader {
    private static final String USAGE = """
            SELECT COALESCE(sum(actual_cost) FILTER (WHERE recent), 0) AS short_cost,
                   count(*) FILTER (WHERE recent) AS short_calls,
                   count(*) FILTER (WHERE recent AND actual_cost IS NULL) AS short_missing,
                   COALESCE(sum(actual_cost), 0) AS week_cost,
                   count(*) AS week_calls,
                   count(*) FILTER (WHERE actual_cost IS NULL) AS week_missing
            FROM (
                SELECT actual_cost, sent_at >= ? AS recent
                FROM public.model_attempt
                WHERE account_id = ? AND budget_mode = 'ADMIN_EXEMPT'
                  AND sent_at >= ? AND sent_at < ?
            ) attempts
            """;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AdminUsageReader(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Window(BigDecimal knownCost, long callCount, long missingCostCount) { }

    public record Usage(Instant observedAt, Window fiveHour, Window sevenDay) { }

    public Usage read(UUID accountId) {
        Instant end = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return jdbc.queryForObject(USAGE, (row, index) ->
                new Usage(end, window(row, "short_"), window(row, "week_")),
                Timestamp.from(end.minus(Duration.ofHours(5))), accountId,
                Timestamp.from(end.minus(Duration.ofDays(7))), Timestamp.from(end));
    }

    private static Window window(ResultSet row, String prefix) throws SQLException {
        return new Window(row.getBigDecimal(prefix + "cost"), row.getLong(prefix + "calls"),
                row.getLong(prefix + "missing"));
    }
}
