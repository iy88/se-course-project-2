package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Outcome;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Purpose;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
            authorize(repository, second);
            repository.notSent(first.callId(), 2L, "EXPIRED");
            repository.confirmSent(second.callId(), java.time.Clock.fixed(time, java.time.ZoneOffset.UTC));
            repository.finish(second.callId(), Outcome.FAILED, time, 9L, 3, 7L, null, 7L, "request", "DIMENSION");
            repository.notSent(first.callId(), 2L, "EXPIRED");
            repository.finish(second.callId(), Outcome.FAILED, time, 9L, 3, 7L, null, 7L, "request", "DIMENSION");
            assertThatThrownBy(() -> repository.notSent(second.callId(), 1L, "LATE"))
                    .isInstanceOf(IllegalStateException.class).hasMessage("MODEL_ATTEMPT_RECORD_FAILED");
            assertThatThrownBy(() -> repository.finish(second.callId(), Outcome.FAILED, time, 9L,
                    3, 0L, null, 7L, "request", "DIMENSION"))
                    .isInstanceOf(IllegalStateException.class).hasMessage("MODEL_ATTEMPT_RECORD_FAILED");
            assertThatThrownBy(() -> repository.finish(UUID.randomUUID(), Outcome.SUCCEEDED, time, 9L,
                    3, 7L, null, 7L, "request", null))
                    .isInstanceOf(IllegalStateException.class).hasMessage("MODEL_ATTEMPT_RECORD_FAILED");
            session.clear();
            var filter = new ModelUsagePort.Filter(time, time.plusSeconds(1), null, null, null, null);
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
            var failed = new ModelUsagePort.Filter(time, time.plusSeconds(1), null, "model", Purpose.MATERIAL_INDEX, Outcome.FAILED);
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
            authorize(repository, sent);
            repository.notSent(unsent.callId(), 1L, "EXPIRED");
            repository.confirmSent(sent.callId(), java.time.Clock.fixed(sent.startedAt(), java.time.ZoneOffset.UTC));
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
            var prepared = new ModelCall(UUID.randomUUID(), "provider-a", "model-a", ModelUsagePort.Operation.EMBEDDING, Purpose.SEARCH_QUERY, Instant.parse("2026-12-04T16:30:00Z"), Outcome.PREPARED, null, null, null, 99L, null, 99L, null, null, a.callId(), null, null, null, null, null);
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

            var filter = new ModelUsagePort.Filter(FROM, TO, null, null, Purpose.SEARCH_QUERY, null);
            var usage = new ModelUsageService(repository);
            var total = new ModelUsagePort.UsageTotals(1, 4, 3, 1, 0, 1, 32L, 6L, 38L, 2, null, 0L);
            var summary = usage.summarize(filter);
            var anchor = FROM.plusSeconds(1800);
            var hours = usage.summarizeWithDaily(new ModelUsagePort.Filter(anchor, anchor.plusSeconds(86400),
                    null, null, Purpose.SEARCH_QUERY, null));
            assertThat(hours.daily()).extracting(ModelUsagePort.DailyBucket::bucketFrom)
                    .containsExactly(anchor, anchor.plusSeconds(20 * 3600));
            assertThat(hours.daily().getFirst().bucketTo()).isEqualTo(anchor.plusSeconds(3600));
            assertThat(hours.summary().totals().sentCount()).isEqualTo(2);

            assertThat(summary.totals()).isEqualTo(total);
            assertThat(summary.byModel()).containsExactly(
                    new ModelUsagePort.ModelTotals("provider-a", "model-a",
                            new ModelUsagePort.UsageTotals(1, 3, 2, 1, 0, 1, 27L, null, 27L, 1, null, 0L)),
                    new ModelUsagePort.ModelTotals("provider-b", "model-b",
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 5L, 6L, 11L, 1, null, 0L)));
            assertThat(summary.byModel().stream().map(ModelUsagePort.ModelTotals::totals)
                    .map(ModelUsagePort.UsageTotals::tokensIn).filter(java.util.Objects::nonNull)
                    .mapToLong(Long::longValue).sum())
                    .isEqualTo(summary.totals().tokensIn());
            assertThat(summary.byModel().stream().map(ModelUsagePort.ModelTotals::totals)
                    .map(ModelUsagePort.UsageTotals::totalTokens).filter(java.util.Objects::nonNull)
                    .mapToLong(Long::longValue).sum())
                    .isEqualTo(summary.totals().totalTokens());

            var daily = usage.summarizeWithDaily(filter);
            assertThat(daily.summary().totals()).isEqualTo(total);
            assertThat(daily.daily()).containsExactly(
                    new ModelUsagePort.DailyBucket(FROM, Instant.parse("2026-12-01T16:00:00Z"),
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, 0L, 27L, 0, 0L, 0L)),
                    new ModelUsagePort.DailyBucket(Instant.parse("2026-12-01T16:00:00Z"),
                            Instant.parse("2026-12-02T16:00:00Z"),
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 5L, 6L, 11L, 1, null, 0L)),
                    new ModelUsagePort.DailyBucket(Instant.parse("2026-12-02T16:00:00Z"),
                            Instant.parse("2026-12-03T16:00:00Z"),
                            new ModelUsagePort.UsageTotals(0, 2, 1, 1, 0, 1, 0L, null, 0L, 1, null, 0L)),
                    new ModelUsagePort.DailyBucket(Instant.parse("2026-12-04T16:00:00Z"), TO,
                            new ModelUsagePort.UsageTotals(1, 0, 0, 0, 0, 0, 0L, 0L, 0L, 0, 0L, 0L)));
            assertThat(daily.daily().stream().map(ModelUsagePort.DailyBucket::totals)
                    .map(ModelUsagePort.UsageTotals::tokensIn).filter(java.util.Objects::nonNull)
                    .mapToLong(Long::longValue).sum()).isEqualTo(total.tokensIn());
            assertThat(daily.daily().stream().map(ModelUsagePort.DailyBucket::totals)
                    .map(ModelUsagePort.UsageTotals::tokensOut).filter(java.util.Objects::nonNull)
                    .mapToLong(Long::longValue).sum()).isEqualTo(total.tokensOut());

            var filtered = new ModelUsagePort.Filter(FROM, TO, null, "model-b", Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            assertThat(usage.summarize(filtered).totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 5L, 6L, 11L, 1, null, 0L));
            assertThat(usage.read(filtered, 1, 20).items()).hasSize(1);
            assertThat(usage.read(filtered, 1, 20).items().getFirst().model()).isEqualTo("model-b");

            var preparedOnly = new ModelUsagePort.Filter(FROM, TO, null, null, Purpose.SEARCH_QUERY, Outcome.PREPARED);
            assertThat(usage.summarize(preparedOnly).totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(1, 0, 0, 0, 0, 0, 0L, 0L, 0L, 0, 0L, 0L));

            var allUnknown = new ModelUsagePort.Filter(FROM, TO, null, null, Purpose.SEARCH_QUERY, Outcome.FAILED);
            var unknownSummary = usage.summarizeWithDaily(allUnknown);
            assertThat(unknownSummary.summary().totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(0, 1, 0, 1, 0, 1, null, null, null, 1, null, 0L));
            assertThat(unknownSummary.daily()).containsExactly(new ModelUsagePort.DailyBucket(
                    Instant.parse("2026-12-02T16:00:00Z"), Instant.parse("2026-12-03T16:00:00Z"),
                    new ModelUsagePort.UsageTotals(0, 1, 0, 1, 0, 1, null, null, null, 1, null, 0L)));

            var empty = new ModelUsagePort.Filter(Instant.parse("2027-01-01T00:00:00Z"), Instant.parse("2027-01-02T00:00:00Z"), null, null, null, null);
            assertThat(usage.summarize(empty).totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, 0L, 0L, 0L, 0, 0L, 0L));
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

            var modelOnly = new ModelUsagePort.Filter(FROM, windowEnd, null, "shared-model", Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            var modelOnlySummary = service.summarize(modelOnly);
            assertThat(modelOnlySummary.totals().sentCount()).isEqualTo(3);
            assertThat(modelOnlySummary.totals().tokensIn()).isEqualTo(60L);
            assertThat(modelOnlySummary.byModel()).containsExactly(
                    new ModelUsagePort.ModelTotals("provider-a", "shared-model",
                            new ModelUsagePort.UsageTotals(0, 2, 2, 0, 0, 0, 40L, null, 40L, 2, null, 0L)),
                    new ModelUsagePort.ModelTotals("provider-b", "shared-model",
                            new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, null, 20L, 1, null, 0L)));
            assertThat(service.read(modelOnly, 1, 20).total()).isEqualTo(3);
            assertThat(service.read(modelOnly, 1, 20).items())
                    .extracting(ModelUsagePort.Attempt::provider)
                    .containsExactly("provider-a", "provider-b", "provider-a");

            var pair = new ModelUsagePort.Filter(FROM, windowEnd, "provider-b", "shared-model", Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            var pairSummary = service.summarize(pair);
            assertThat(pairSummary.totals()).isEqualTo(
                    new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, null, 20L, 1, null, 0L));
            assertThat(pairSummary.byModel()).containsExactly(new ModelUsagePort.ModelTotals("provider-b",
                    "shared-model", new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, null, 20L, 1, null, 0L)));
            var pairDaily = service.summarizeWithDaily(pair);
            assertThat(pairDaily.daily()).containsExactly(new ModelUsagePort.DailyBucket(
                    Instant.parse("2026-12-01T16:00:00Z"), windowEnd,
                    new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 20L, null, 20L, 1, null, 0L)));
            assertThat(service.read(pair, 1, 20).items()).singleElement().satisfies(row -> {
                assertThat(row.provider()).isEqualTo("provider-b");
                assertThat(row.model()).isEqualTo("shared-model");
            });
            assertThat(service.read(modelOnly, 2, 2).items()).hasSize(1);
            assertThat(service.read(modelOnly, 2, 2).hasNext()).isFalse();

            var providerOnly = new ModelUsagePort.Filter(FROM, windowEnd, "provider-b", null, Purpose.SEARCH_QUERY, Outcome.SUCCEEDED);
            assertThat(service.summarize(providerOnly).totals().tokensIn()).isEqualTo(25L);
            assertThat(service.read(providerOnly, 1, 20).items())
                    .extracting(ModelUsagePort.Attempt::model)
                    .containsExactly("shared-model", "other-model");
            assertThat(service.summarizeWithDaily(pair).summary()).isEqualTo(pairSummary);
        });
    }

    @Test
    void nonGeneratingCallsCannotTurnMissingGenerationOutputIntoReportedZero() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            var usage = new ModelUsageService(repository);
            var filter = new ModelUsagePort.Filter(FROM, TO, null, null, Purpose.SEARCH_QUERY, null);
            var at = FROM.plusSeconds(30);
            for (var operation : List.of(ModelUsagePort.Operation.RERANK, ModelUsagePort.Operation.EMBEDDING)) {
                sent(repository, "vendor", operation.name(), operation, Purpose.SEARCH_QUERY,
                        at.toString(), Outcome.SUCCEEDED, 4L, null, 4L, null);
            }
            sent(repository, "vendor", "gen", ModelUsagePort.Operation.GENERATION, Purpose.SEARCH_QUERY,
                    at.toString(), Outcome.SUCCEEDED, 2L, null, 2L, null);
            var missing = usage.summarizeWithDaily(filter);
            var before = new ModelUsagePort.UsageTotals(0, 3, 3, 0, 0, 0, 10L, null, 10L, 1, null, 0);
            assertThat(missing.summary().totals()).isEqualTo(before);
            assertThat(missing.daily().getFirst().totals()).isEqualTo(before);
            var zero = new ModelCall(UUID.randomUUID(), "vendor", "gen", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, at, Outcome.PREPARED, null, 1, null, null, null, null, null,
                    null, null, null, null, null, null, null);
            authorize(repository, zero);
            repository.confirmSent(zero.callId(), java.time.Clock.fixed(at, java.time.ZoneOffset.UTC));
            repository.finish(zero.callId(), Outcome.SUCCEEDED, at, 1L, null,
                    3L, 0L, 3L, 0L, "reported", null, BigDecimal.ZERO);
            var known = usage.summarizeWithDaily(filter);
            var after = new ModelUsagePort.UsageTotals(0, 4, 4, 0, 0, 0, 13L, 0L, 13L, 1, 0L, 0);
            assertThat(known.summary().totals()).isEqualTo(after);
            assertThat(known.daily().getFirst().totals()).isEqualTo(after);
        });
    }

    @Test
    void aggregatesApplicableFieldsPerDispatchAndKeepsInflightOutOfMissingCount() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            var usage = new ModelUsageService(repository);
            var filter = new ModelUsagePort.Filter(FROM, TO, null, null, Purpose.SEARCH_QUERY, null);
            var at = FROM.plusSeconds(30);
            sent(repository, "vendor", "rank", ModelUsagePort.Operation.RERANK, Purpose.SEARCH_QUERY,
                    at.toString(), Outcome.SUCCEEDED, 4L, null, 4L, null);
            var rank = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 4L, 0L, 4L, 0, 0L, 0);
            var first = usage.summarizeWithDaily(filter);
            assertThat(first.summary().totals()).isEqualTo(rank);
            assertThat(first.daily().getFirst().totals()).isEqualTo(rank);
            assertThat(usage.read(filter, 1, 10).items().getFirst().tokensOut()).isNull();

            var inflight = new ModelCall(UUID.randomUUID(), "vendor", "gen", ModelUsagePort.Operation.GENERATION,
                    Purpose.SEARCH_QUERY, at, Outcome.PREPARED, null, 1, null, null, null, null, null,
                    null, null, null, null, null, null, null);
            authorize(repository, inflight);
            repository.confirmSent(inflight.callId(), java.time.Clock.fixed(at, java.time.ZoneOffset.UTC));
            var pending = usage.summarizeWithDaily(filter);
            assertThat(pending.summary().totals())
                    .isEqualTo(new ModelUsagePort.UsageTotals(1, 2, 1, 0, 0, 0, 4L, null, 4L, 0, null, 0));
            repository.finish(inflight.callId(), Outcome.SUCCEEDED, at, 1L, null,
                    6L, 0L, 6L, 0L, "reported", null, BigDecimal.ZERO);
            sent(repository, "vendor", "gen", ModelUsagePort.Operation.GENERATION, Purpose.SEARCH_QUERY,
                    at.toString(), Outcome.SUCCEEDED, 2L, null, null, null);
            var mixed = usage.summarizeWithDaily(filter);
            var total = new ModelUsagePort.UsageTotals(0, 3, 3, 0, 0, 0, 12L, 0L, 10L, 1, 0L, 0);
            assertThat(mixed.summary().totals()).isEqualTo(total);
            assertThat(mixed.daily().getFirst().totals()).isEqualTo(total);
            assertThat(mixed.summary().byModel()).extracting(ModelUsagePort.ModelTotals::totals)
                    .containsExactly(new ModelUsagePort.UsageTotals(0, 2, 2, 0, 0, 0, 8L, 0L, 6L, 1, 0L, 0), rank);
        });
    }

    @Test
    void readsCacheAndSendFieldsAndCountsAuthorizedUnsentAttempts() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            var time = Instant.parse("2026-12-15T00:00:00Z");
            var budget = new NoOpBudget();
            var sentCall = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.GENERATION, Purpose.QA_GENERATION, time, Outcome.PREPARED, null, 1, null, null, null, null, null, null, null, null, null, null, null, null);
            repository.prepareAuthorized(sentCall, authorizationRequest(sentCall.callId(), Purpose.QA_GENERATION,
                    time), budget);
            repository.confirmSent(sentCall.callId(), java.time.Clock.fixed(time.plusMillis(5), java.time.ZoneOffset.UTC));
            repository.finish(sentCall.callId(), Outcome.SUCCEEDED, time.plusMillis(10), 10L, null,
                    100L, 20L, 120L, 40L, "provider-request", null, new BigDecimal("0.000120"));

            var unsent = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING, Purpose.SEARCH_QUERY, time.plusSeconds(1), Outcome.PREPARED, null, 1, null, null, null, null, null, null, null, null, null, null, null, null);
            repository.prepareAuthorized(unsent, authorizationRequest(unsent.callId(), Purpose.SEARCH_QUERY,
                    time.plusSeconds(1)), budget);
            repository.notSent(unsent.callId(), time.plusSeconds(1).plusMillis(2), 2L,
                    "EMBEDDING_SEND_WINDOW_EXPIRED");
            session.clear();

            var filter = new ModelUsagePort.Filter(time, time.plusSeconds(2), null, null, null, null);
            var usage = new ModelUsageService(repository);
            var summary = usage.summarize(filter);
            assertThat(summary.totals().sentCount()).isOne();
            assertThat(summary.totals().cacheHitInputTokens()).isEqualTo(40L);
            assertThat(summary.totals().authorizedUnsentCount()).isOne();
            var qa = new ModelUsagePort.Filter(time, time.plusSeconds(2), null, null, Purpose.QA_GENERATION, null);
            var attempt = usage.read(qa, 1, 20).items().getFirst();
            assertThat(attempt.cacheHitInputTokens()).isEqualTo(40L);
            assertThat(attempt.sent()).isTrue();
            assertThat(attempt.sentAt()).isEqualTo(time.plusMillis(5));
            assertThat(attempt.endedAt()).isEqualTo(time.plusMillis(10));
        });
    }

    @Test
    void recoveredAuthorizedUnsentIsSeparateFromSentUnknownAndUsage() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            var budget = new NoOpBudget();
            var time = Instant.parse("2026-12-16T16:30:00Z");
            var unsent = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING, Purpose.SEARCH_QUERY, time, Outcome.PREPARED, null, 1, null, null, null, null, null, null, null, null, null, null, null, null);
            repository.prepareAuthorized(unsent, authorizationRequest(unsent.callId(), Purpose.SEARCH_QUERY, time),
                    budget);
            update(session, "UPDATE public.model_attempt "
                    + "SET send_before = clock_timestamp() - INTERVAL '61 seconds' WHERE call_id = ?",
                    unsent.callId());
            session.clear();
            repository.recoverExpiredReservations(budget);
            session.clear();

            var sentUnknown = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.GENERATION, Purpose.QA_GENERATION, time.plusSeconds(1), Outcome.PREPARED, null, 1, null, null, null, null, null, null, null, null, null, null, null, null);
            authorize(repository, sentUnknown);
            repository.confirmSent(sentUnknown.callId(), java.time.Clock.fixed(time.plusMillis(1500), java.time.ZoneOffset.UTC));
            repository.finish(sentUnknown.callId(), Outcome.UNKNOWN, time.plusSeconds(3), 5L, null,
                    null, null, null, "provider-request", "PROVIDER_TIMEOUT");
            session.clear();

            var filter = new ModelUsagePort.Filter(time.minusSeconds(1), time.plusSeconds(10), null, null, null, null);
            var usage = new ModelUsageService(repository);
            var expected = new ModelUsagePort.UsageTotals(0, 1, 0, 0, 1, 0, null, null, null, 1, null, 1);
            var summary = usage.summarize(filter);
            assertThat(summary.totals()).isEqualTo(expected);
            assertThat(summary.byModel()).containsExactly(
                    new ModelUsagePort.ModelTotals("provider", "model", expected));
            var daily = usage.summarizeWithDaily(filter);
            assertThat(daily.summary().totals()).isEqualTo(expected);
            assertThat(daily.daily()).containsExactly(new ModelUsagePort.DailyBucket(filter.from(), filter.to(),
                    expected));

            var rows = usage.read(filter, 1, 20).items();
            assertThat(rows).hasSize(2);
            assertThat(rows).filteredOn(row -> row.callId().equals(unsent.callId())).singleElement()
                    .satisfies(row -> {
                        assertThat(row.sent()).isFalse();
                        assertThat(row.outcome()).isEqualTo(Outcome.UNKNOWN);
                    });
            assertThat(rows).filteredOn(row -> row.callId().equals(sentUnknown.callId())).singleElement()
                    .satisfies(row -> {
                        assertThat(row.sent()).isTrue();
                        assertThat(row.outcome()).isEqualTo(Outcome.UNKNOWN);
                    });
        });
    }

    @Test
    void recoveryOnlyTouchesExpiredI02EmbeddingAttempts() {
        withSession(session -> {
            var repository = new JpaModelCallRepository(session);
            var budget = new NoOpBudget();
            var time = Instant.parse("2026-12-15T01:00:00Z");
            var i02 = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING, Purpose.SEARCH_QUERY, time, Outcome.PREPARED, null, 1, null, null, null, null, null, null, null, null, null, null, null, null);
            repository.prepareAuthorized(i02, authorizationRequest(i02.callId(), Purpose.SEARCH_QUERY, time),
                    budget);
            var qa = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING, Purpose.QA_QUERY, time, Outcome.PREPARED, null, 1, null, null, null, null, null, null, null, null, null, null, null, null);
            repository.prepareAuthorized(qa, authorizationRequest(qa.callId(), Purpose.QA_QUERY, time), budget);
            update(session, "UPDATE public.model_attempt "
                    + "SET send_before = clock_timestamp() - INTERVAL '61 seconds' WHERE call_id IN (?, ?)",
                    i02.callId(), qa.callId());
            session.clear();

            repository.recoverExpiredReservations(budget);
            session.clear();

            var i02Row = row(session, i02.callId());
            assertThat(i02Row.outcome()).isEqualTo("UNKNOWN");
            assertThat(i02Row.errorCode()).isEqualTo("EMBEDDING_RECOVERY_UNKNOWN");
            assertThat(i02Row.outboundState()).isEqualTo("AUTHORIZED");
            assertThat(i02Row.sentAt()).isNull();
            assertThat(i02Row.endedAt()).isNotNull();
            var qaRow = row(session, qa.callId());
            assertThat(qaRow.outcome()).isEqualTo("PREPARED");
            assertThat(qaRow.errorCode()).isNull();
            assertThat(qaRow.outboundState()).isEqualTo("AUTHORIZED");
            assertThat(qaRow.endedAt()).isNull();
            assertThat(budget.releases).containsExactly(i02.callId());
        });
    }

    private static void authorize(JpaModelCallRepository repository, ModelCall call) {
        repository.prepareAuthorized(call, authorizationRequest(call.callId(), call.purpose(), call.startedAt()),
                new NoOpBudget());
    }

    private static ModelCall sent(JpaModelCallRepository repository, String provider, String model,
            ModelUsagePort.Operation operation, Purpose purpose, String startedAt, Outcome outcome, Long tokensIn,
            Long tokensOut, Long totalTokens, UUID retryOf) {
        var call = new ModelCall(UUID.randomUUID(), provider, model, operation, purpose, Instant.parse(startedAt), Outcome.PREPARED, null, null, null, null, null, null, null, null, retryOf, null, null, null, null, null);
        authorize(repository, call);
        repository.confirmSent(call.callId(), java.time.Clock.fixed(call.startedAt(), java.time.ZoneOffset.UTC));
        repository.finish(call.callId(), outcome, call.startedAt(), 1L, null, tokensIn, tokensOut, totalTokens,
                "request", null);
        return call;
    }

    private static ModelCall call(Instant time) {
        return call(time, null);
    }

    private static ModelCall call(Instant time, String requestKey) {
        return new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING, Purpose.MATERIAL_INDEX, time, Outcome.PREPARED, null, 2, null, null, null, null, null, null, null, requestKey, null, null, null, null);
    }

    private static ModelBudgetPort.AuthorizationRequest authorizationRequest(UUID callId, Purpose purpose,
            Instant time) {
        return new ModelBudgetPort.AuthorizationRequest(callId, ModelBudgetPort.Actor.account(
                UUID.fromString("11111111-1111-4111-8111-111111111111")), "provider", "model",
                ModelUsagePort.Operation.EMBEDDING, purpose, "price-v1", 1000L, null, null,
                "permit-" + callId, time.plusSeconds(2), time.plusSeconds(1));
    }

    private static void update(Session session, String sql, UUID... ids) {
        session.doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < ids.length; index++) {
                    statement.setObject(index + 1, ids[index]);
                }
                statement.executeUpdate();
            }
        });
    }

    private static AttemptState row(Session session, UUID callId) {
        return session.doReturningWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT outcome, error_code, outbound_state, sent_at, ended_at "
                    + "FROM public.model_attempt WHERE call_id = ?")) {
                statement.setObject(1, callId);
                try (var result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new IllegalStateException("Attempt not found: " + callId);
                    }
                    return new AttemptState(result.getString(1), result.getString(2), result.getString(3),
                            result.getTimestamp(4) == null ? null : result.getTimestamp(4).toInstant(),
                            result.getTimestamp(5) == null ? null : result.getTimestamp(5).toInstant());
                }
            }
        });
    }

    private record AttemptState(String outcome, String errorCode, String outboundState, Instant sentAt,
            Instant endedAt) { }

    private static final class NoOpBudget implements ModelBudgetPort {
        private final List<UUID> releases = new ArrayList<>();

        @Override
        public Decision authorize(AuthorizationRequest request) {
            return new Authorized(new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER,
                    false, request.actor().accountId(), "price-v1", UUID.randomUUID(), 1, 1, 1, null, null,
                    BigDecimal.ZERO, request.sendBefore().minusSeconds(1), request.sendBefore()));
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            return null;
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
            releases.add(attemptId);
        }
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
