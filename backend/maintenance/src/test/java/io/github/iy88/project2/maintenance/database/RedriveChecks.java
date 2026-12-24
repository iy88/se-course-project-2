package io.github.iy88.project2.maintenance.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.maintenance.cli.Maintenance;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexWakeSignal;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.index.IndexExecutor;
import io.github.iy88.project2.search.index.IndexGenerationStore;
import io.github.iy88.project2.search.index.IndexWorkScheduler;
import io.github.iy88.project2.search.index.IndexWorker;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import org.postgresql.PGConnection;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

final class RedriveChecks {
    private RedriveChecks() {}

    static void verify(Path file, JdbcTemplate app, JdbcTemplate owner) throws Exception {
        UUID epoch = app.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
        var runtime = mock(RuntimeStateStore.class);
        var state = Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, epoch, "sk03-test"));
        when(runtime.current()).thenReturn(state);
        when(runtime.lockCurrent()).thenReturn(state);
        var store = new IndexExecutionStore(app, Clock.systemUTC(), runtime, IndexWakeSignal.NONE, event -> {});
        app.update("""
                INSERT INTO public.search_index_cleanup
                    (index_scope, kind, subject_id, candidate_id, publication_epoch, status, next_attempt_at)
                VALUES ('redrive-test', 'COURSE', gen_random_uuid(), gen_random_uuid(), 7, 'PENDING', now())
                """);
        var old = store.claimCleanup().orElseThrow();
        store.finishCleanup(old, false, "INDEX_CLEANUP_FAILED");
        String[] args = {"task", "redrive", "--env-file=" + file, "SEARCH_INDEX_CLEANUP", old.scope(),
                Long.toString(old.cleanupAttempt()), epoch.toString(), "--operator", "maintainer", "--reason", "repair"};
        assertThrows(DataAccessException.class, () -> app.queryForObject("""
                SELECT project2_maintenance.redrive_index_cleanup('redrive-test', 2, ?, 'student', 'repair')
                """, Long.class, epoch));
        assertThrows(DataAccessException.class, () -> app.update("DELETE FROM project2_maintenance.task_redrive"));
        reject(args, 3, "public.search_index_cleanup", IllegalArgumentException.class);
        reject(args, 4, "redrive-test' OR true --", IllegalStateException.class);
        reject(args, 5, "1", IllegalStateException.class);
        reject(args, 6, UUID.randomUUID().toString(), IllegalStateException.class);
        reject(args, 10, " ", IllegalArgumentException.class);
        app.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
        assertThrows(IllegalStateException.class, () -> Maintenance.run(args, Map.of()));
        app.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN'");
        try (var listener = app.getDataSource().getConnection(); var statement = listener.createStatement()) {
            statement.execute("LISTEN " + PostgresNotificationChannels.OUTBOX);
            assertEquals("Queued SEARCH_INDEX_CLEANUP attempt 3", Maintenance.run(args, Map.of()));
            assertEquals(PostgresNotificationChannels.OUTBOX,
                    listener.unwrap(PGConnection.class).getNotifications(3000)[0].getName());
        }
        assertThrows(IllegalStateException.class, () -> Maintenance.run(args, Map.of()));
        assertEquals(1, owner.queryForObject("""
                SELECT count(*) FROM project2_maintenance.task_redrive WHERE task_key = 'redrive-test'
                  AND failed_attempt = 2 AND next_attempt = 3 AND recovery_epoch = ?
                  AND operator_name = 'maintainer' AND reason = 'repair' AND database_login = current_user
                  AND failure_code = 'INDEX_CLEANUP_FAILED'
                """, Integer.class, epoch));
        var delivery = app.queryForMap("""
                SELECT message_id, recovery_epoch FROM public.async_outbox WHERE producer = 'runtime'
                 AND routing_key = 'runtime.recover' AND source_type = 'runtime_recovery'
                 AND event_or_task_id = source_id AND payload_ref = source_id::text AND publish_state = 'PENDING'
                """);
        var wake = (UUID) delivery.get("recovery_epoch");
        assertEquals(epoch, wake);
        var projections = mock(SearchProjection.class);
        var generations = mock(IndexGenerationStore.class);
        when(generations.indexName("redrive-test")).thenReturn(Optional.of("redrive-index"));
        when(projections.exists("redrive-index")).thenReturn(true);
        try (var scheduler = new IndexWorkScheduler(Clock.systemUTC())) {
            var worker = new IndexWorker(store, mock(IndexExecutor.class), projections, generations,
                    scheduler, Clock.systemUTC());
            store.finishCleanup(old, true, null);
            assertEquals("PENDING", status(app));
            worker.recoveryRequested(new RecoveryRequested(wake));
            for (int i = 0; i < 300 && !"DONE".equals(status(app)); i++) {
                Thread.sleep(20);
            }
            assertEquals("DONE", status(app));
            org.mockito.Mockito.verify(projections).deleteScope("redrive-index", old.scope());
        }
        assertEquals(1, app.update("DELETE FROM public.async_outbox WHERE message_id = ? AND recovery_epoch = ?",
                delivery.get("message_id"), epoch));
        assertEquals(1, app.update("""
                DELETE FROM public.search_index_cleanup WHERE index_scope = 'redrive-test' AND status = 'DONE'
                AND cleanup_attempt = 3 AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                """, old.subjectId(), old.candidateId(), old.publicationEpoch()));
    }

    private static String status(JdbcTemplate app) {
        return app.queryForObject("SELECT status FROM public.search_index_cleanup WHERE index_scope = 'redrive-test'",
                String.class);
    }

    private static void reject(String[] args, int index, String value, Class<? extends Exception> failure) {
        var changed = args.clone();
        changed[index] = value;
        assertThrows(failure, () -> Maintenance.run(changed, Map.of()));
    }
}
