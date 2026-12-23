package io.github.iy88.project2.qa.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.AsyncOutboxEntity;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.support.TransactionTemplate;

class GenerationOutboxPostgresIT {
    private static final QaGenerationOptions.Frozen FROZEN = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified()).frozen();

    static PGSimpleDataSource isolatedDataSource() {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        return source;
    }

    static EntityManagerFactory entityManagerFactory(PGSimpleDataSource source) {
        var config = new Configuration().addAnnotatedClass(AsyncOutboxEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        return config.buildSessionFactory();
    }

    @Test
    void retriesKeepDistinctDeadlineAndCompletionRows() {
        var source = isolatedDataSource();
        Flyway.configure().dataSource(source).load().migrate();
        try (var factory = entityManagerFactory(source)) {
            var manager = new JpaTransactionManager(factory);
            var em = SharedEntityManagerCreator.createSharedEntityManager(factory);
            var store = new JpaOutboxStore(em, new PostgresOutboxNotification(em), manager);
            UUID epoch = UUID.randomUUID();
            var runtime = mock(RuntimeStateStore.class);
            when(runtime.current()).thenReturn(Optional.of(
                    new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, epoch, "test")));
            var outbox = new GenerationOutbox(runtime, store, new QaGenerationTopology(2));
            UUID generation = UUID.randomUUID();
            var task = new GenerationPayloads.ModelTask(UUID.randomUUID(), UUID.randomUUID(), 1, FROZEN);
            var receipt = new GenerationPayloads.ModelCompleted(task.taskId(), generation, "SUCCEEDED", "ref");
            Instant now = Instant.now();
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                for (int attempt = 0; attempt < 2; attempt++) {
                    outbox.dispatchGenerationInTx(generation, 0, 1, now, FROZEN);
                    outbox.scheduleDeadlineInTx(generation, now.plusSeconds(30));
                    outbox.scheduleDeadlineInTx(generation, now.plusSeconds(45));
                    outbox.dispatchModelInTx(QaGenerationTopology.MODEL_QUERY_EMBEDDING, task, now);
                    outbox.completeModelInTx(receipt, now);
                }
                assertThat(em.createQuery("select count(o) from AsyncOutboxEntity o where o.recoveryEpoch = :epoch",
                        Long.class).setParameter("epoch", epoch).getSingleResult()).isEqualTo(5L);
                tx.setRollbackOnly();
            });
        }
    }
}
