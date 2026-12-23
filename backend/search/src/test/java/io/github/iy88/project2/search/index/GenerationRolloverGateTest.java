package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

class GenerationRolloverGateTest {
    private static final UUID EPOCH = UUID.randomUUID();
    private final GenerationRolloverStore store = mock(GenerationRolloverStore.class);
    private final IndexGenerationStore generations = mock(IndexGenerationStore.class);
    private final IndexExecutor executor = mock(IndexExecutor.class);
    private final SearchProjection projection = mock(SearchProjection.class);
    private final EmbeddingService embedding = mock(EmbeddingService.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final EmbeddingSettings target = new EmbeddingSettings("dashscope", "model", 4, 1000,
            "rag-chunks-gtest-", "gnext", "rag-chunks-gtest-gnext");

    @Test
    void aClosedRecoveryGateStopsTheRolloverBeforeAnyRegistrationOrBuild() {
        when(runtime.current()).thenReturn(Optional.of(state(AsyncRuntimeState.GateState.FENCED)));

        rollover().runDue();

        verifyNoInteractions(store, generations, executor, projection, embedding, jdbc);
    }

    @Test
    void recoveryRequestedEventRunsTheRollover() {
        when(runtime.current()).thenReturn(Optional.of(state(AsyncRuntimeState.GateState.OPEN)));
        when(embedding.settings()).thenReturn(target);
        when(store.register(target)).thenReturn(target);
        when(store.pending("gnext")).thenReturn(false);
        when(generations.active()).thenReturn(Optional.of(new IndexGeneration("gnext", "model", 4,
                target.indexName(), "ACTIVE")));
        var rollover = rollover();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(GenerationRollover.class, () -> rollover);
            context.refresh();
            context.publishEvent(new RecoveryRequested(EPOCH));
        }
        verify(store).register(target);
    }

    @Test
    void aGateThatClosesDuringTheBuildStopsBeforeReEmbeddingAndActivation() throws Exception {
        when(runtime.current()).thenReturn(Optional.of(state(AsyncRuntimeState.GateState.OPEN)),
                Optional.of(state(AsyncRuntimeState.GateState.OPEN)),
                Optional.of(state(AsyncRuntimeState.GateState.FENCED)));
        when(embedding.settings()).thenReturn(target);
        when(store.register(target)).thenReturn(target);
        when(store.pending("gnext")).thenReturn(true);
        when(generations.active()).thenReturn(Optional.of(new IndexGeneration("gold", "model", 3,
                "rag-chunks-gtest-gold", "ACTIVE")));
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 1,
                "sha256:gate", null, null, null, "VERIFIED", "gold", "gold:scope", 3, 1, 1, "sha256:gate", IndexDocumentBuilder.RULES_VERSION,
                "VERIFIED", null);
        when(store.inventory()).thenReturn(List.of(attempt));
        when(jdbc.execute(any(ConnectionCallback.class))).thenAnswer(call -> {
            call.<ConnectionCallback<Void>>getArgument(0).doInConnection(lockedConnection());
            return null;
        });

        rollover().runDue();

        verify(store).register(target);
        verify(projection, never()).ensureIndex(any(), anyInt());
        verify(executor, never()).rebuild(any(), any());
        verify(store, never()).activate(any(), any(), any(), any());
    }

    @Test
    void aGateThatClosesInsideTheInventoryStopsBeforeReEmbeddingAndActivation() throws Exception {
        when(runtime.current()).thenReturn(Optional.of(state(AsyncRuntimeState.GateState.OPEN)),
                Optional.of(state(AsyncRuntimeState.GateState.OPEN)),
                Optional.of(state(AsyncRuntimeState.GateState.OPEN)),
                Optional.of(state(AsyncRuntimeState.GateState.FENCED)));
        when(embedding.settings()).thenReturn(target);
        when(store.register(target)).thenReturn(target);
        when(store.pending("gnext")).thenReturn(true);
        when(generations.active()).thenReturn(Optional.of(new IndexGeneration("gold", "model", 3,
                "rag-chunks-gtest-gold", "ACTIVE")));
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 1,
                "sha256:gate", null, null, null, "VERIFIED", "gold", "gold:scope", 3, 1, 1, "sha256:gate", IndexDocumentBuilder.RULES_VERSION,
                "VERIFIED", null);
        when(store.inventory()).thenReturn(List.of(attempt));
        when(jdbc.execute(any(ConnectionCallback.class))).thenAnswer(call -> {
            call.<ConnectionCallback<Void>>getArgument(0).doInConnection(lockedConnection());
            return null;
        });

        rollover().runDue();

        verify(projection).ensureIndex(target.indexName(), target.dimensions());
        verify(executor, never()).rebuild(any(), any());
        verify(executor, never()).restore(any(), any());
        verify(projection, never()).verify(any(), any());
        verify(store, never()).activate(any(), any(), any(), any());
    }

    @Test
    void aGateThatClosesDuringVerificationStopsBeforeActivation() throws Exception {
        var open = state(AsyncRuntimeState.GateState.OPEN);
        when(runtime.current()).thenReturn(Optional.of(open), Optional.of(open), Optional.of(open),
                Optional.of(open), Optional.of(open), Optional.of(state(AsyncRuntimeState.GateState.FENCED)));
        successfulBuild();

        rollover().runDue();

        verify(projection).verify(target.indexName(), "gold:scope");
        verify(store, never()).activate(any(), any(), any(), any());
    }

    @Test
    void aGateThatReopensUnderAnotherEpochStopsBeforeActivation() throws Exception {
        var open = state(AsyncRuntimeState.GateState.OPEN);
        var rotated = new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "rollover-it");
        when(runtime.current()).thenReturn(Optional.of(open), Optional.of(open), Optional.of(open),
                Optional.of(open), Optional.of(open), Optional.of(rotated));
        successfulBuild();

        rollover().runDue();

        verify(projection).verify(target.indexName(), "gold:scope");
        verify(store, never()).activate(any(), any(), any(), any());
    }

    @Test
    void activationRejectsAClosedRecoveryGate() {
        var activationStore = new GenerationRolloverStore(jdbc, generations, runtime);
        when(runtime.lockCurrent()).thenReturn(Optional.of(state(AsyncRuntimeState.GateState.FENCED)));

        assertThat(activationStore.activate("gold", target, List.of(), EPOCH)).isFalse();

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void activationRejectsAnotherOpenRecoveryEpoch() {
        var activationStore = new GenerationRolloverStore(jdbc, generations, runtime);
        when(runtime.lockCurrent()).thenReturn(Optional.of(state(AsyncRuntimeState.GateState.OPEN)));

        assertThat(activationStore.activate("gold", target, List.of(), UUID.randomUUID())).isFalse();

        verify(jdbc, never()).execute(anyString());
    }

    private void successfulBuild() throws Exception {
        when(embedding.settings()).thenReturn(target);
        when(store.register(target)).thenReturn(target);
        when(store.pending("gnext")).thenReturn(true);
        when(generations.active()).thenReturn(Optional.of(new IndexGeneration("gold", "model", 3,
                "rag-chunks-gtest-gold", "ACTIVE")));
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 1,
                "sha256:gate", null, null, null, "VERIFIED", "gold", "gold:scope", 3, 1, 1, "sha256:gate",
                IndexDocumentBuilder.RULES_VERSION, "VERIFIED", null);
        when(store.inventory()).thenReturn(List.of(attempt));
        var candidate = mock(EmbeddingService.class);
        when(embedding.forSettings(target)).thenReturn(candidate);
        when(candidate.embed(any(), any(), any(), any(), any(), any())).thenReturn(
                new EmbeddingService.Result("request", 1L, 1L, List.of(new float[] {1, 2, 3, 4})));
        var manifest = new SearchProjection.Manifest(0, "sha256:gate", 0);
        when(executor.rebuild(attempt, candidate)).thenReturn(
                new IndexExecutor.Projected(attempt, manifest, new float[0]));
        when(projection.verify(target.indexName(), attempt.indexScope())).thenReturn(manifest);
        when(jdbc.execute(any(ConnectionCallback.class))).thenAnswer(call -> {
            call.<ConnectionCallback<Void>>getArgument(0).doInConnection(lockedConnection());
            return null;
        });
    }

    private GenerationRollover rollover() {
        return new GenerationRollover(jdbc, store, generations, executor, projection, embedding, runtime);
    }

    private static AsyncRuntimeState state(AsyncRuntimeState.GateState gate) {
        return new AsyncRuntimeState(gate, EPOCH, "rollover-it");
    }

    /** The session-level build lock is granted to this scheduler. */
    private static Connection lockedConnection() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement lock = mock(PreparedStatement.class);
        PreparedStatement unlock = mock(PreparedStatement.class);
        ResultSet granted = mock(ResultSet.class);
        when(connection.prepareStatement(startsWith("SELECT pg_try_advisory_lock"))).thenReturn(lock);
        when(connection.prepareStatement(startsWith("SELECT pg_advisory_unlock"))).thenReturn(unlock);
        when(lock.executeQuery()).thenReturn(granted);
        when(granted.next()).thenReturn(true);
        when(granted.getBoolean(1)).thenReturn(true);
        return connection;
    }
}
