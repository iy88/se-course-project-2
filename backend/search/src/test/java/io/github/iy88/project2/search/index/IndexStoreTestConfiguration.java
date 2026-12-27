package io.github.iy88.project2.search.index;

import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@Configuration
@EnableTransactionManagement(proxyTargetClass = true)
class IndexStoreTestConfiguration {
    @Bean
    MutableClock clock() {
        return new MutableClock(Instant.parse("2026-12-11T01:00:00Z"));
    }

    @Bean
    MutableRuntime runtimeStateStore() {
        return new MutableRuntime();
    }

    @Bean
    IndexExecutionStore indexExecutionStore(JdbcTemplate jdbc, Clock clock, RuntimeStateStore runtime,
            ApplicationEventPublisher events) {
        return new IndexExecutionStore(jdbc, clock, runtime, IndexWakeSignal.NONE, events);
    }

    @Bean
    IndexGenerationStore indexGenerationStore(JdbcTemplate jdbc) {
        return new IndexGenerationStore(jdbc);
    }

    @Bean
    SemanticCourseCatalogPort semanticCourseCatalog() {
        return mock(SemanticCourseCatalogPort.class);
    }

    @Bean
    SemanticVectorSource semanticVectorSource(JdbcTemplate jdbc, RuntimeStateStore runtime,
            IndexGenerationStore generations, SemanticCourseCatalogPort catalog, IndexExecutionStore store) {
        return new SemanticVectorSource(jdbc, runtime, generations, catalog, store);
    }

    @Bean
    OutboxStore semanticOutboxStore() {
        return mock(OutboxStore.class);
    }

    @Bean
    GenerationRolloverStore generationRolloverStore(JdbcTemplate jdbc, IndexGenerationStore generations,
            RuntimeStateStore runtime, OutboxStore outbox) {
        return new GenerationRolloverStore(jdbc, generations, runtime, new SemanticEventOutbox(outbox, runtime));
    }

    @Bean
    SnapshotStore snapshotStore(JdbcTemplate jdbc) {
        return new SnapshotStore(jdbc);
    }

    /** In-memory recovery gate and epoch; the application reads the same port from PostgreSQL. */
    static final class MutableRuntime implements RuntimeStateStore {
        private volatile AsyncRuntimeState state = open();

        private static AsyncRuntimeState open() {
            return new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "index-it");
        }

        void reset() {
            state = open();
        }

        void fence() {
            state = new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, state.recoveryEpoch(), "index-it");
        }

        void rotate() {
            state = open();
        }

        UUID epoch() {
            return state.recoveryEpoch();
        }

        @Override
        public Optional<AsyncRuntimeState> current() {
            return Optional.of(state);
        }

        @Override
        public Optional<AsyncRuntimeState> lockCurrent() {
            // In-memory runtime has no row to lock; the IT drives the port directly.
            return current();
        }
    }

    static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
