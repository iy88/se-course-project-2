CREATE TABLE public.account_llm_quota_command (
    actor_id uuid NOT NULL,
    operation text NOT NULL CHECK (operation IN ('POLICY', 'RESET')),
    idempotency_key text NOT NULL,
    request_digest text NOT NULL,
    response_body text NOT NULL,
    PRIMARY KEY (actor_id, operation, idempotency_key)
);

ALTER TABLE public.account_llm_quota_reset_event ADD COLUMN batch_id uuid;
CREATE INDEX account_llm_quota_batch ON public.account_llm_quota_reset_event (batch_id) WHERE batch_id IS NOT NULL;
CREATE INDEX account_llm_quota_reset_history
    ON public.account_llm_quota_reset_event (account_id, occurred_at DESC, reset_id);
ALTER TABLE public.account_llm_budget_reservation
    ADD COLUMN progress_seq bigint NOT NULL DEFAULT -1,
    ADD COLUMN progress_input bigint,
    ADD COLUMN progress_output bigint,
    ADD COLUMN progress_total bigint,
    ADD COLUMN progress_image bigint,
    ADD COLUMN progress_queries bigint,
    ADD COLUMN progress_documents bigint,
    ADD COLUMN progress_cache_hit bigint;

CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;
CREATE INDEX account_email_contains ON public.account USING gin (lower(email_normalized) public.gin_trgm_ops);
CREATE INDEX account_display_name_contains ON public.account USING gin (lower(display_name) public.gin_trgm_ops);

-- A missing provider measurement is distinct from a reported zero.
ALTER TABLE public.account_llm_quota_usage
    ALTER COLUMN tokens_in DROP NOT NULL,
    ALTER COLUMN tokens_out DROP NOT NULL,
    ALTER COLUMN total_tokens DROP NOT NULL,
    ALTER COLUMN embedding_tokens DROP NOT NULL,
    ALTER COLUMN image_input_tokens DROP NOT NULL,
    ALTER COLUMN rerank_query_units DROP NOT NULL,
    ALTER COLUMN rerank_document_units DROP NOT NULL;

CREATE INDEX account_llm_budget_last_settlement
    ON public.account_llm_budget_reservation
        (account_id, global_reset_epoch, account_reset_epoch, policy_revision, settled_at DESC)
    WHERE settled_at IS NOT NULL;

-- Use the same generation and statement clock for filtering, paging and projection.
CREATE VIEW public.account_llm_quota_consumption AS
SELECT snapshot.*,
       -- Reservations and releases update last_used_at without recording a settlement.
       (SELECT max(r.settled_at)
        FROM public.account_llm_budget_reservation r
        WHERE r.account_id = snapshot.id AND r.global_reset_epoch = snapshot.global_reset_epoch
          AND r.account_reset_epoch = snapshot.account_reset_epoch AND r.policy_revision = snapshot.config_revision
          AND r.settled_at IS NOT NULL) AS last_consumed_at,
       week_id IS NOT NULL OR short_id IS NOT NULL AS active_window,
       CASE WHEN role = 'ADMIN' THEN 'EXEMPT'
            WHEN week_id IS NULL AND short_id IS NULL THEN 'UNSTARTED'
            WHEN week_used > week_limit OR short_used > short_limit THEN 'DEBT'
            WHEN week_used >= week_limit AND short_used >= short_limit THEN 'BOTH_EXHAUSTED'
            WHEN week_used >= week_limit THEN 'SEVEN_DAY_EXHAUSTED'
            WHEN short_used >= short_limit THEN 'FIVE_HOUR_EXHAUSTED'
            ELSE 'ACTIVE' END AS quota_state
FROM (
    SELECT a.id, a.role, p.config_revision, p.global_reset_epoch,
           coalesce(s.account_reset_epoch, 1) AS account_reset_epoch,
           coalesce(s.row_version, 0) AS row_version,
           w.window_id AS week_id, w.window_start AS week_start, w.window_end AS week_end,
           p.seven_day_cost_limit AS week_limit, coalesce(w.settled_cost, 0) AS week_used,
           coalesce(w.reserved_cost, 0) AS week_reserved,
           h.window_id AS short_id, h.window_start AS short_start, h.window_end AS short_end,
           p.five_hour_cost_limit AS short_limit, coalesce(h.settled_cost, 0) AS short_used,
           coalesce(h.reserved_cost, 0) AS short_reserved
    FROM public.account a CROSS JOIN public.llm_quota_policy p
    LEFT JOIN public.account_llm_quota_state s ON s.account_id = a.id AND a.role <> 'ADMIN'
    LEFT JOIN public.account_llm_quota_window w ON w.window_id = s.seven_day_window_id
        AND w.account_id = a.id AND w.window_type = 'SEVEN_DAY'
        AND w.policy_revision = p.config_revision AND w.global_reset_epoch = p.global_reset_epoch
        AND s.policy_revision = p.config_revision AND s.global_reset_epoch = p.global_reset_epoch
        AND w.account_reset_epoch = s.account_reset_epoch
        AND w.window_start <= statement_timestamp() AND w.window_end > statement_timestamp()
    LEFT JOIN public.account_llm_quota_window h ON h.window_id = s.five_hour_window_id
        AND h.account_id = a.id AND h.window_type = 'FIVE_HOUR'
        AND h.policy_revision = p.config_revision AND h.global_reset_epoch = p.global_reset_epoch
        AND s.policy_revision = p.config_revision AND s.global_reset_epoch = p.global_reset_epoch
        AND h.account_reset_epoch = s.account_reset_epoch
        AND h.window_start <= statement_timestamp() AND h.window_end > statement_timestamp()
) snapshot;
