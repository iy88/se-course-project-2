package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Outcome;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Purpose;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class JpaModelCallRepositoryIT {
    @Test
    void queriesStablePagesAndSeparatesUnsentFromFailedBillableCalls() {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var config = new Configuration().addAnnotatedClass(ModelCallEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        try (var factory = config.buildSessionFactory(); var session = factory.openSession()) {
            var tx = session.beginTransaction();
            try {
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
                assertThat(summary.totals().knownTotalTokens()).isEqualTo(7L);
                var firstPage = usage.read(filter, 1, 1);
                assertThat(firstPage.total()).isEqualTo(2);
                assertThat(firstPage.hasNext()).isTrue();
                assertThat(firstPage.asOf()).isNotNull();
                var secondPage = usage.read(filter, 2, 1);
                assertThat(secondPage.items().getFirst().callId())
                        .isNotEqualTo(firstPage.items().getFirst().callId());
                assertThat(secondPage.hasNext()).isFalse();
                var failed = new ModelUsagePort.Filter(time, time.plusSeconds(1), "model",
                        Purpose.MATERIAL_INDEX, Outcome.FAILED);
                assertThat(repository.count(failed)).isOne();
                assertThat(repository.all(failed)).singleElement().satisfies(row -> {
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
            } finally {
                tx.rollback();
            }
        }
    }

    private ModelCall call(Instant time) {
        return call(time, null);
    }

    private ModelCall call(Instant time, String requestKey) {
        return new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING,
                Purpose.MATERIAL_INDEX, time, Outcome.PREPARED, null, 2, null, null, null, null, null, null, null,
                requestKey);
    }
}
