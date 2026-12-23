package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class IndexExecutionStorePostCommitTest {
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID EPOCH = UUID.randomUUID();

    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private IndexWakeSignal wake;
    private RecordingListener listener;
    private IndexExecutionStore store;
    private PlatformTransactionManager transactions;
    private RuntimeStateStore runtime;

    @BeforeEach
    void start() {
        jdbc = mock(JdbcTemplate.class);
        wake = mock(IndexWakeSignal.class);
        runtime = mock(RuntimeStateStore.class);
        when(runtime.lockCurrent()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "1")));
        listener = new RecordingListener();
        var platform = new AnnotationConfigApplicationContext();
        platform.registerBean(JdbcTemplate.class, () -> jdbc);
        platform.registerBean(Clock.class, () -> CLOCK);
        platform.registerBean(RuntimeStateStore.class, () -> runtime);
        platform.registerBean(IndexWakeSignal.class, () -> wake);
        platform.registerBean(RecordingListener.class, () -> listener);
        platform.registerBean(PlatformTransactionManager.class, NoOpTransactions::new);
        platform.registerBean(IndexExecutionStore.class,
                () -> new IndexExecutionStore(jdbc, CLOCK, runtime, wake, platform));
        platform.register(TransactionConfiguration.class);
        platform.refresh();
        context = platform;
        store = context.getBean(IndexExecutionStore.class);
        transactions = context.getBean(PlatformTransactionManager.class);
    }

    @AfterEach
    void stop() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void announcesVerifiedReceiptOnlyAfterCommitWithTheStableCandidate() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        var claim = claim();
        var verification = new PublicationPort.Verification("gtest", 3, "scope-verified", 1, 1,
                "sha256:verified");
        var outer = new TransactionTemplate(transactions);
        outer.executeWithoutResult(status -> {
            assertThat(store.markVerified(claim, verification, 1)).isTrue();
            assertThat(listener.events).isEmpty();
        });

        assertThat(listener.events).containsExactly(claim.attempt().candidate());
        verifyNoInteractions(wake);
    }

    @Test
    void rollsBackReceiptAnnouncementAndWakeWithTheTransaction() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        var claim = claim();
        var verification = new PublicationPort.Verification("gtest", 3, "scope-rollback", 1, 1,
                "sha256:rollback");
        var outer = new TransactionTemplate(transactions);
        outer.executeWithoutResult(status -> {
            assertThat(store.markVerified(claim, verification, 1)).isTrue();
            store.markRetryable(claim, "INDEX_DEPENDENCY_UNAVAILABLE", Duration.ofSeconds(5));
            status.setRollbackOnly();
        });

        assertThat(listener.events).isEmpty();
        verifyNoInteractions(wake);
    }

    @Test
    void aFailingListenerDoesNotBreakTheTransactionOrThePublisher() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        listener.failure = new IllegalStateException("listener");
        var claim = claim();
        var verification = new PublicationPort.Verification("gtest", 3, "scope-failing", 1, 1,
                "sha256:failing");
        var outer = new TransactionTemplate(transactions);
        assertThatCode(() -> outer.executeWithoutResult(status ->
                assertThat(store.markVerified(claim, verification, 1)).isTrue()))
                .doesNotThrowAnyException();

        assertThat(listener.events).containsExactly(claim.attempt().candidate());
    }

    @Test
    void schedulesRetryWaitAtItsDueInstantAfterCommit() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        var claim = claim();
        var outer = new TransactionTemplate(transactions);
        outer.executeWithoutResult(status -> {
            store.markRetryable(claim, "INDEX_DEPENDENCY_UNAVAILABLE", Duration.ofSeconds(5));
            verifyNoInteractions(wake);
        });

        verify(wake).wakeAt(NOW.plusSeconds(5));
        verify(wake, never()).wake();
    }

    @Test
    void wakesOnlyWhenRegisterPersistsARow() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, UUID.randomUUID(),
                UUID.randomUUID(), 1, "sha256:intent");
        var intent = new PublicationPort.Intent(candidate, null, null, null);
        var outer = new TransactionTemplate(transactions);
        outer.executeWithoutResult(status -> {
            store.register(intent);
            verifyNoInteractions(wake);
        });
        verify(wake).wake();

        reset(wake);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        outer.executeWithoutResult(status -> store.register(intent));
        verifyNoInteractions(wake);
    }

    @Test
    void exhaustedReceiptAlsoAnnouncesTheCandidateAfterCommit() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        var claim = claim();
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                store.markExhausted(claim, "INDEX_DEPENDENCY_UNAVAILABLE"));
        assertThat(listener.events).containsExactly(claim.attempt().candidate());
    }

    @Test
    void stableCandidateCanReplayTheLatestReceipt() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        var claim = claim();
        var candidate = claim.attempt().candidate();
        var verification = new PublicationPort.Verification("gtest", 3, "scope-replay", 1, 1,
                "sha256:replay");
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                assertThat(store.markVerified(claim, verification, 1)).isTrue());
        var verified = new IndexAttempt(candidate.kind(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch(), claim.attempt().attempt(), candidate.inputDigest(), null, null,
                null, "VERIFIED", "gtest", "scope-replay", 3, 1, 1, "sha256:replay", IndexDocumentBuilder.RULES_VERSION,
                "VERIFIED",
                null);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<IndexAttempt>>any(),
                any(Object[].class))).thenReturn(List.of(verified));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);

        var expected = listener.events.getFirst();
        var receipt = store.lockLatestReceipt(expected).orElseThrow();
        assertThat(receipt.outcome()).isEqualTo(PublicationPort.Outcome.VERIFIED);
        assertThat(receipt.verification().indexScope()).isEqualTo("scope-replay");
    }

    private static IndexExecutionStore.Claim claim() {
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 1,
                "sha256:event", null, null, null, "RUNNING", null, null, null, null, null, null, null, null,
                null);
        return new IndexExecutionStore.Claim(attempt, EPOCH);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TransactionConfiguration {
    }

    static final class RecordingListener {
        final List<PublicationPort.Candidate> events = new ArrayList<>();
        RuntimeException failure;

        @EventListener
        void on(PublicationPort.ReceiptAvailable event) {
            events.add(event.candidate());
            if (failure != null) {
                throw failure;
            }
        }
    }

    static final class NoOpTransactions extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return TransactionSynchronizationManager.isActualTransactionActive();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
