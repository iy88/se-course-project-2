package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Outcome;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Purpose;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.hibernate.Session;
import org.hibernate.cfg.Configuration;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class JpaModelCallRepositoryIT {
    private static final Instant FROM = Instant.parse("2026-12-01T15:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-04T17:00:00Z");
    private static SessionFactory factory;

    @BeforeAll
    static void startDatabase() {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var config = new Configuration().addAnnotatedClass(ModelCallEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        factory = config.buildSessionFactory();
    }

    @AfterAll
    static void stopDatabase() {
        if (factory != null) {
            factory.close();
        }
    }

    @Test
    void queriesStablePagesAndSeparatesUnsentFromFailedBillableCalls() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            var time = Instant.parse("2026-12-12T00:00:00Z");
            var first = call(time);
            var second = call(time);
            repository.prepare(first);
            repository.prepare(second);
            repository.notSent(first.callId(), 2L, "EXPIRED");
            repository.finish(second.callId(), Outcome.FAILED, time, 9L, 3, 7L, null, 7L, "request", "DIMENSION");
            repository.notSent(second.callId(), 1L, "LATE");
            session.clear();
            var filter = new ModelUsagePort.Filter(time, time.plusSeconds(1), null, null, null);
            var usage = new ModelUsageService(repository);
            var summary = usage.summarize(filter);
            assertThat(summary.totals().sentCount()).isOne();
            assertThat(summary.totals().preparedCount()).isOne();
            assertThat(summary.totals().totalTokens()).isEqualTo(7L);
            var firstPage = usage.read(filter, 1, 1);
            assertThat(firstPage.total()).isEqualTo(2);
            assertThat(firstPage.hasNext()).isTrue();
            assertThat(firstPage.asOf()).isNotNull();
            var secondPage = usage.read(filter, 2, 1);
            assertThat(secondPage.items().getFirst().callId())
                    .isNotEqualTo(firstPage.items().getFirst().callId());
            assertThat(secondPage.hasNext()).isFalse();
            var beyondLast = usage.read(filter, 3, 1);
            assertThat(beyondLast.items()).isEmpty();
            assertThat(beyondLast.total()).isEqualTo(2);
            assertThat(beyondLast.hasNext()).isFalse();
            var atOffsetBound = usage.read(filter, 501, 20);
            assertThat(atOffsetBound.items()).isEmpty();
            assertThat(atOffsetBound.hasNext()).isFalse();
            assertThatThrownBy(() -> usage.read(filter, 502, 20))
                    .isInstanceOf(IllegalArgumentException.class);
            var failed = new ModelUsagePort.Filter(time, time.plusSeconds(1), "model",
                    Purpose.MATERIAL_INDEX, Outcome.FAILED);
            assertThat(repository.count(failed)).isOne();
            assertThat(repository.find(failed, 0, 10)).singleElement().satisfies(row -> {
                assertThat(row.errorCode()).isEqualTo("DIMENSION");
                assertThat(row.providerRequestId()).isEqualTo("request");
            });
            // A resend of a request is linked to the call that was sent, never to one that was not.
            String requestKey = "sha256:batch";
            var unsent = call(time.plusSeconds(1), requestKey);
            var sent = call(time.plusSeconds(2), requestKey);
            repository.prepare(unsent);
            repository.prepare(sent);
            repository.notSent(unsent.callId(), 1L, "EXPIRED");
            repository.finish(sent.callId(), Outcome.FAILED, time, 9L, 3, 7L, null, 7L, "request", "FAILED");
            session.clear();
            assertThat(repository.lastSentCall(requestKey)).get().extracting(ModelCall::callId)
                    .isEqualTo(sent.callId());
            assertThat(repository.lastSentCall("sha256:another-batch")).isEmpty();
        });
    }

    @Test
    void aggregatesTotalsGroupsAndShanghaiDaysInPostgres() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            var a = sent(repository, "provider-a", "model-a", ModelUsagePort.Operation.EMBEDDING,
                    Purpose.SEARCH_QUERY, "2026-12-01T15:30:00Z", Outcome.SUCCEEDED, 27L, null, 27L, null);
            sent(repository, "provider-a", "model-a", ModelUsagePort.Operation.EMBEDDING,
                    Purpose.SEARCH_QUERY, "2026-12-02T16:30:00Z", Outcome.SUCCEEDED, 0L, null, 0L, null);
            sent(repository, "provider-a", "model-a", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-02T17:00:00Z", Outcome.FAILED, null, null, null,
                    a.callId());
            var prepared = new ModelCall(UUID.randomUUID(), "provider-a", "model-a",
                    ModelUsagePort.Operation.EMBEDDING, Purpose.SEARCH_QUERY,
                    Instant.parse("2026-12-04T16:30:00Z"), Outcome.PREPARED, null, null, null, 99L, null, 99L,
                    null, null, a.callId(), null);
            repository.prepare(prepared);
            sent(repository, "provider-b", "model-b", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-02T12:00:00Z", Outcome.SUCCEEDED, 5L, 6L, 11L, null);
            sent(repository, "provider-a", "model-a", ModelUsagePort.Operation.EMBEDDING,
                    Purpose.MATERIAL_INDEX, "2026-12-03T12:00:00Z", Outcome.SUCCEEDED, 100L, null, 100L, null);
            sent(repository, "provider-b", "model-b", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-01T14:59:59.999Z", Outcome.SUCCEEDED, 1L, 1L, 2L,
                    null);
            sent(repository, "provider-b", "model-b", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-04T17:00:00Z", Outcome.SUCCEEDED, 1L, 1L, 2L, null);
            session.clear();

            var filter = new ModelUsagePort.Filter(FROM, TO, null, Purpose.SEARCH_QUERY, null);
            var usage = new ModelUsageService(repository);
            var total = new ModelUsagePort.UsageTotals(1, 4, 3, 1, 0, 1, 32, 6, 38, 1);
            var summary = usage.summarize(filter);

            assertThat(summary.totals()).isEqualTo(total);
            assertThat(summary.byModel()).containsExactly(
                    new ModelUsagePort.ModelTotals("provider-a", "model-a",
                            new ModelUsagePort.UsageTotals(1, 3, 2, 1, 0, 1, 27, 0, 27, 1)),
                    new ModelUsagePort.ModelTotals("provider-b", "model-b",
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 5, 6, 11, 0)));
            assertThat(summary.byModel().stream().map(ModelUsagePort.ModelTotals::totals)
                    .mapToLong(ModelUsagePort.UsageTotals::tokensIn).sum())
                    .isEqualTo(summary.totals().tokensIn());
            assertThat(summary.byModel().stream().map(ModelUsagePort.ModelTotals::totals)
                    .mapToLong(ModelUsagePort.UsageTotals::totalTokens).sum())
                    .isEqualTo(summary.totals().totalTokens());

            var daily = usage.summarizeWithDaily(filter);
            assertThat(daily.summary().totals()).isEqualTo(total);
            assertThat(daily.daily()).containsExactly(
                    new ModelUsagePort.DailyBucket(FROM, Instant.parse("2026-12-01T16:00:00Z"),
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27, 0, 27, 0)),
                    new ModelUsagePort.DailyBucket(Instant.parse("2026-12-01T16:00:00Z"),
                            Instant.parse("2026-12-02T16:00:00Z"),
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 5, 6, 11, 0)),
                    new ModelUsagePort.DailyBucket(Instant.parse("2026-12-02T16:00:00Z"),
                            Instant.parse("2026-12-03T16:00:00Z"),
                            new ModelUsagePort.UsageTotals(0, 2, 1, 1, 0, 1, 0, 0, 0, 1)),
                    new ModelUsagePort.DailyBucket(Instant.parse("2026-12-04T16:00:00Z"), TO,
                            new ModelUsagePort.UsageTotals(1, 0, 0, 0, 0, 0, 0, 0, 0, 0)));
            assertThat(daily.daily().stream().map(ModelUsagePort.DailyBucket::totals)
                    .mapToLong(ModelUsagePort.UsageTotals::tokensIn).sum()).isEqualTo(total.tokensIn());
            assertThat(daily.daily().stream().map(ModelUsagePort.DailyBucket::totals)
                    .mapToLong(ModelUsagePort.UsageTotals::tokensOut).sum()).isEqualTo(total.tokensOut());

            var filtered = new ModelUsagePort.Filter(FROM, TO, "model-b", Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            assertThat(usage.summarize(filtered).totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 5, 6, 11, 0));
            assertThat(usage.read(filtered, 1, 20).items()).hasSize(1);
            assertThat(usage.read(filtered, 1, 20).items().getFirst().model()).isEqualTo("model-b");

            var preparedOnly = new ModelUsagePort.Filter(FROM, TO, null, Purpose.SEARCH_QUERY, Outcome.PREPARED);
            assertThat(usage.summarize(preparedOnly).totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(1, 0, 0, 0, 0, 0, 0, 0, 0, 0));

            var allUnknown = new ModelUsagePort.Filter(FROM, TO, null, Purpose.SEARCH_QUERY, Outcome.FAILED);
            var unknownSummary = usage.summarizeWithDaily(allUnknown);
            assertThat(unknownSummary.summary().totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(0, 1, 0, 1, 0, 1, 0, 0, 0, 1));
            assertThat(unknownSummary.daily()).containsExactly(new ModelUsagePort.DailyBucket(
                    Instant.parse("2026-12-02T16:00:00Z"), Instant.parse("2026-12-03T16:00:00Z"),
                    new ModelUsagePort.UsageTotals(0, 1, 0, 1, 0, 1, 0, 0, 0, 1)));

            var empty = new ModelUsagePort.Filter(Instant.parse("2027-01-01T00:00:00Z"),
                    Instant.parse("2027-01-02T00:00:00Z"), null, null, null);
            assertThat(usage.summarize(empty).totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
            assertThat(usage.summarize(empty).byModel()).isEmpty();
            assertThat(usage.summarizeWithDaily(empty).daily()).isEmpty();
        });
    }

    @Test
    void filtersExactProviderModelPairsAcrossSummaryDailyAndStablePages() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            sent(repository, "provider-a", "shared-model", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-01T15:30:00Z", Outcome.SUCCEEDED, 10L, null, 10L, null);
            sent(repository, "provider-b", "shared-model", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-01T16:30:00Z", Outcome.SUCCEEDED, 20L, null, 20L, null);
            sent(repository, "provider-a", "shared-model", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-01T16:45:00Z", Outcome.SUCCEEDED, 30L, null, 30L, null);
            sent(repository, "provider-b", "other-model", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, "2026-12-01T15:40:00Z", Outcome.SUCCEEDED, 5L, null, 5L, null);
            session.clear();

            var windowEnd = Instant.parse("2026-12-02T00:00:00Z");
            var service = new ModelUsageService(repository);

            var modelOnly = new ModelUsagePort.Filter(FROM, windowEnd, null, "shared-model",
                    Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            var modelOnlySummary = service.summarize(modelOnly);
            assertThat(modelOnlySummary.totals().sentCount()).isEqualTo(3);
            assertThat(modelOnlySummary.totals().tokensIn()).isEqualTo(60L);
            assertThat(modelOnlySummary.byModel()).containsExactly(
                    new ModelUsagePort.ModelTotals("provider-a", "shared-model",
                            new ModelUsagePort.UsageTotals(0, 2, 2, 0, 0, 0, 40L, 0L, 40L, 0)),
                    new ModelUsagePort.ModelTotals("provider-b", "shared-model",
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, 0L, 20L, 0)));
            assertThat(service.read(modelOnly, 1, 20).total()).isEqualTo(3);
            assertThat(service.read(modelOnly, 1, 20).items())
                    .extracting(ModelUsagePort.Attempt::provider)
                    .containsExactly("provider-a", "provider-b", "provider-a");

            var pair = new ModelUsagePort.Filter(FROM, windowEnd, "provider-b", "shared-model",
                    Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            var pairSummary = service.summarize(pair);
            assertThat(pairSummary.totals()).isEqualTo(
                    new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, 0L, 20L, 0));
            assertThat(pairSummary.byModel()).containsExactly(new ModelUsagePort.ModelTotals("provider-b",
                    "shared-model", new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, 0L, 20L, 0)));
            var pairDaily = service.summarizeWithDaily(pair);
            assertThat(pairDaily.daily()).containsExactly(new ModelUsagePort.DailyBucket(
                    Instant.parse("2026-12-01T16:00:00Z"), windowEnd,
                    new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, 0L, 20L, 0)));
            assertThat(service.read(pair, 1, 20).items()).singleElement().satisfies(row -> {
                assertThat(row.provider()).isEqualTo("provider-b");
                assertThat(row.model()).isEqualTo("shared-model");
            });
            assertThat(service.read(modelOnly, 2, 2).items()).hasSize(1);
            assertThat(service.read(modelOnly, 2, 2).hasNext()).isFalse();

            var providerOnly = new ModelUsagePort.Filter(FROM, windowEnd, "provider-b", null,
                    Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            assertThat(service.summarize(providerOnly).totals().tokensIn()).isEqualTo(25L);
            assertThat(service.read(providerOnly, 1, 20).items())
                    .extracting(ModelUsagePort.Attempt::model)
                    .containsExactly("shared-model", "other-model");
            assertThat(service.summarizeWithDaily(pair).summary()).isEqualTo(pairSummary);
        });
    }

    private static ModelCall sent(JpaModelCallRepository repository, String provider, String model,
            ModelUsagePort.Operation operation, Purpose purpose, String startedAt, Outcome outcome, Long tokensIn,
            Long tokensOut, Long totalTokens, UUID retryOf) {
        var call = new ModelCall(UUID.randomUUID(), provider, model, operation, purpose, Instant.parse(startedAt),
                Outcome.PREPARED, null, null, null, null, null, null, null, null, retryOf, null);
        repository.prepare(call);
        repository.finish(call.callId(), outcome, call.startedAt(), 1L, null, tokensIn, tokensOut, totalTokens,
                "request", null);
        return call;
    }

    private static ModelCall call(Instant time) {
        return call(time, null);
    }

    private static ModelCall call(Instant time, String requestKey) {
        return new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING,
                Purpose.MATERIAL_INDEX, time, Outcome.PREPARED, null, 2, null, null, null, null, null, null, null,
                requestKey);
    }

    private static void withSession(SessionAction action) {
        try (var session = factory.openSession()) {
            var tx = session.beginTransaction();
            try {
                action.run(session);
            } finally {
                tx.rollback();
            }
        }
    }

    @FunctionalInterface
    private interface SessionAction {
        void run(Session session);
    }
}
