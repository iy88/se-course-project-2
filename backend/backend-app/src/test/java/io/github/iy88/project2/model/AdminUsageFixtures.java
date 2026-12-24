package io.github.iy88.project2.model;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

record AdminUsageFixtures(JdbcTemplate jdbc, Instant end) {
    void insertBoundaryCalls(UUID admin) {
        Instant recent = end.minus(Duration.ofHours(5));
        Instant weekStart = end.minus(Duration.ofDays(7));
        usageAttempt(admin, "ADMIN_EXEMPT", recent, "0.000000000001");
        usageAttempt(admin, "ADMIN_EXEMPT", recent.minusMillis(1), "1.2");
        usageAttempt(admin, "ADMIN_EXEMPT", weekStart, "2.5");
        usageAttempt(admin, "ADMIN_EXEMPT", weekStart.minusMillis(1), "10");
        usageAttempt(admin, "ADMIN_EXEMPT", end, "20");
        usageAttempt(admin, "ADMIN_EXEMPT", end.minusSeconds(1), null);
        usageAttempt(admin, "ADMIN_EXEMPT", end.minusSeconds(2), "0");
        usageAttempt(admin, "ADMIN_EXEMPT", null, null);
        usageAttempt(admin, "SYSTEM_EXEMPT", recent, "30");
        usageAttempt(admin, "STUDENT_OR_TEACHER", recent, "40");
        usageAttempt(UUID.randomUUID(), "ADMIN_EXEMPT", recent, "50");
    }

    private void usageAttempt(UUID account, String mode, Instant sent, String cost) {
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, account_id, budget_mode, provider, model, operation, purpose,
                     started_at, sent_at, outbound_state, outcome, actual_cost)
                VALUES (?, ?, ?, 'test', 'test', 'GENERATION', 'QA_GENERATION', ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), account, mode, Timestamp.from(sent == null ? end : sent.minusSeconds(1)),
                sent == null ? null : Timestamp.from(sent), sent == null ? "AUTHORIZED" : "SENT",
                cost == null ? "PREPARED" : "SUCCEEDED", cost == null ? null : new BigDecimal(cost));
    }
}
