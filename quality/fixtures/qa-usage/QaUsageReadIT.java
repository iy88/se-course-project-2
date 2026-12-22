package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Purpose;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

/** Runs against the isolated model provider checkout and its database migrations. */
class QaUsageReadIT {
    private static final Instant FROM = Instant.parse("2026-12-01T15:00:00Z");

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing " + name);
        }
        return value;
    }

    private static SessionFactory openFactory() {
        String url = required("I02_PG_TEST_URL");
        if (!url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it")) {
            throw new IllegalStateException("Requires the isolated local PostgreSQL integration database");
        }
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(required("I02_PG_TEST_USERNAME"));
        source.setPassword(required("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var config = new Configuration().addAnnotatedClass(ModelCallEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        return config.buildSessionFactory();
    }

    @Test
    void readsTheSameQaDispatchAndCacheFactsAcrossSummaryDaysAndDetails() {
        try (var factory = openFactory(); var session = factory.openSession()) {
            var transaction = session.beginTransaction();
            try {
                verifyQaUsage(session);
            } finally {
                transaction.rollback();
            }
        }
    }

    private static void verifyQaUsage(Session session) {
        var midnight = Instant.parse("2026-12-01T16:00:00Z");
        var end = midnight.plusSeconds(60);
        var zero = qaAttempt(session, "provider-a", "shared-model", FROM, true, 0L);
        var missing = qaAttempt(session, "provider-a", "shared-model", midnight, true, null);
        var cached = qaAttempt(session, "provider-a", "shared-model", midnight.plusSeconds(10), true, 6L);
        var unconfirmed = qaAttempt(session, "provider-a", "shared-model", midnight.plusSeconds(20), false, null);
        qaAttempt(session, "provider-b", "shared-model", FROM, true, 9L);
        qaAttempt(session, "provider-a", "other-model", FROM, true, 9L);
        qaAttempt(session, "provider-a", "shared-model", end, true, 9L);
        session.clear();

        var service = new ModelUsageService(new JpaModelCallRepository(session));
        var filter = new ModelUsagePort.Filter(FROM, end, "provider-a", "shared-model", Purpose.QA_GENERATION, null);
        var summary = service.summarize(filter);
        assertThat(summary.totals().sentCount()).isEqualTo(3);
        assertThat(summary.totals().authorizedUnsentCount()).isOne();
        assertThat(summary.totals().cacheHitInputTokens()).isEqualTo(6);
        assertThat(summary.byModel()).containsExactly(
                new ModelUsagePort.ModelTotals("provider-a", "shared-model", summary.totals()));

        var days = service.summarizeWithDaily(filter);
        assertThat(days.summary().totals()).isEqualTo(summary.totals());
        assertThat(days.daily()).extracting(ModelUsagePort.DailyBucket::bucketFrom).containsExactly(FROM, midnight);
        var first = days.daily().getFirst().totals();
        var second = days.daily().getLast().totals();
        assertThat(first.sentCount()).isOne();
        assertThat(first.authorizedUnsentCount()).isZero();
        assertThat(first.cacheHitInputTokens()).isZero();
        assertThat(second.sentCount()).isEqualTo(2);
        assertThat(second.authorizedUnsentCount()).isOne();
        assertThat(second.cacheHitInputTokens()).isEqualTo(6);

        var page = service.read(filter, 1, 20);
        assertThat(page.total()).isEqualTo(4);
        assertThat(page.items()).extracting(ModelUsagePort.Attempt::callId)
                .containsExactly(unconfirmed, cached, missing, zero);
        assertThat(page.items()).extracting(ModelUsagePort.Attempt::sentAt)
                .containsExactly(null, midnight.plusSeconds(11), midnight.plusSeconds(1), FROM.plusSeconds(1));
        assertThat(page.items()).extracting(ModelUsagePort.Attempt::cacheHitInputTokens)
                .containsExactly(null, 6L, null, 0L);
    }

    // Seed the provider's persisted dispatch evidence without making any external model calls.
    private static UUID qaAttempt(Session session, String provider, String model, Instant startedAt,
            boolean sent, Long cache) {
        UUID id = UUID.randomUUID();
        session.createNativeMutationQuery("""
                INSERT INTO public.model_attempt (call_id, provider, model, operation, purpose, started_at,
                    authorized_at, outbound_state, sent_at, ended_at, outcome, error_code, tokens_in, tokens_out,
                    total_tokens, cache_hit_input_tokens)
                VALUES (:id, :provider, :model, 'GENERATION', 'QA_GENERATION', :started, :started, :outbound,
                    :sent, :ended, :outcome, :error, :input, :output, :total, :cache)
                """).setParameter("id", id).setParameter("provider", provider).setParameter("model", model)
                .setParameter("started", startedAt).setParameter("outbound", sent ? "SENT" : "AUTHORIZED")
                .setParameter("sent", sent ? startedAt.plusSeconds(1) : null, Instant.class)
                .setParameter("ended", startedAt.plusSeconds(2)).setParameter("outcome", sent ? "SUCCEEDED" : "UNKNOWN")
                .setParameter("error", sent ? null : "MODEL_RECOVERY_UNCONFIRMED", String.class)
                .setParameter("input", sent ? 10L : null, Long.class).setParameter("output", sent ? 2L : null, Long.class)
                .setParameter("total", sent ? 12L : null, Long.class).setParameter("cache", cache, Long.class)
                .executeUpdate();
        return id;
    }
}
