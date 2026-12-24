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
        assertEquals("Queued SEARCH_INDEX_CLEANUP attempt 3", Maintenance.run(args, Map.of()));
        assertThrows(IllegalStateException.class, () -> Maintenance.run(args, Map.of()));
        assertEquals(1, owner.queryForObject("""
                SELECT count(*) FROM project2_maintenance.task_redrive WHERE task_key = 'redrive-test'
                  AND failed_attempt = 2 AND next_attempt = 3 AND recovery_epoch = ?
                  AND operator_name = 'maintainer' AND reason = 'repair' AND database_login = current_user
                  AND failure_code = 'INDEX_CLEANUP_FAILED'
                """, Integer.class, epoch));
        var next = store.claimCleanup().orElseThrow();
        assertEquals(old.scope(), next.scope());
        assertEquals(old.subjectId(), next.subjectId());
        assertEquals(old.candidateId(), next.candidateId());
        assertEquals(old.publicationEpoch(), next.publicationEpoch());
        assertEquals(3L, next.cleanupAttempt());
        store.finishCleanup(old, true, null);
        assertEquals("RUNNING", app.queryForObject(
                "SELECT status FROM public.search_index_cleanup WHERE index_scope = 'redrive-test'", String.class));
        store.finishCleanup(next, true, null);
        assertEquals(1, app.update("DELETE FROM public.search_index_cleanup WHERE index_scope = 'redrive-test' AND status = 'DONE'"));
    }

    private static void reject(String[] args, int index, String value, Class<? extends Exception> failure) {
        var changed = args.clone();
        changed[index] = value;
        assertThrows(failure, () -> Maintenance.run(changed, Map.of()));
    }
}
