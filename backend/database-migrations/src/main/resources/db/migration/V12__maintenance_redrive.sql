-- Keep maintenance records outside the application's public-schema DML grants.
CREATE SCHEMA IF NOT EXISTS project2_maintenance;
REVOKE ALL ON SCHEMA project2_maintenance FROM PUBLIC;

CREATE TABLE project2_maintenance.task_redrive (
    task_kind text NOT NULL,
    task_key text NOT NULL,
    recovery_epoch uuid NOT NULL,
    failed_attempt bigint NOT NULL CHECK (failed_attempt > 0),
    next_attempt bigint NOT NULL CHECK (next_attempt = failed_attempt + 1),
    failure_code text,
    operator_name text NOT NULL CHECK (length(btrim(operator_name)) BETWEEN 1 AND 128),
    database_login text NOT NULL DEFAULT session_user,
    reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 500),
    requested_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (task_kind, task_key, recovery_epoch, failed_attempt)
);

-- Only expedite an existing failed cleanup. The worker claims the next attempt and
-- rechecks scope safety before deletion. A stale operator request cannot target a later failure.
CREATE FUNCTION project2_maintenance.redrive_index_cleanup(
    scope_key text, expected_attempt bigint, expected_epoch uuid, actor text, justification text
) RETURNS bigint LANGUAGE sql SECURITY INVOKER SET search_path = pg_catalog AS $$
    WITH gate AS (
        SELECT recovery_epoch FROM public.async_runtime_state
        WHERE singleton AND gate_state = 'OPEN' AND recovery_epoch = expected_epoch FOR SHARE
    ), failed AS (
        SELECT c.index_scope, c.cleanup_attempt, c.failure_code, g.recovery_epoch
        FROM gate g CROSS JOIN public.search_index_cleanup c
        WHERE c.index_scope = scope_key AND c.status = 'FAILED'
          AND c.cleanup_attempt = expected_attempt
          AND NOT EXISTS (SELECT 1 FROM public.search_active_scope a WHERE a.index_scope = c.index_scope)
        FOR UPDATE OF c
    ), requeued AS (
        UPDATE public.search_index_cleanup c
        SET status = 'PENDING', failure_code = NULL, next_attempt_at = now(), updated_at = now()
        FROM failed f WHERE c.index_scope = f.index_scope
        RETURNING f.index_scope, f.cleanup_attempt, f.failure_code, f.recovery_epoch
    )
    INSERT INTO project2_maintenance.task_redrive
        (task_kind, task_key, recovery_epoch, failed_attempt, next_attempt, failure_code, operator_name, reason)
    SELECT 'SEARCH_INDEX_CLEANUP', index_scope, recovery_epoch, cleanup_attempt, cleanup_attempt + 1,
           failure_code, actor, justification
    FROM requeued RETURNING next_attempt
$$;
REVOKE ALL ON FUNCTION project2_maintenance.redrive_index_cleanup(text, bigint, uuid, text, text) FROM PUBLIC;
