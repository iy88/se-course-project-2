CREATE INDEX account_llm_budget_last_settlement
    ON public.account_llm_budget_reservation
        (account_id, global_reset_epoch, account_reset_epoch, policy_revision, settled_at DESC)
    WHERE settled_at IS NOT NULL;

-- Reservations and releases update last_used_at without recording a settlement.
CREATE VIEW public.account_llm_quota_consumption AS
SELECT q.*,
       (SELECT max(r.settled_at)
        FROM public.account_llm_budget_reservation r
        WHERE r.account_id = q.id AND r.global_reset_epoch = q.global_reset_epoch
          AND r.account_reset_epoch = q.account_reset_epoch AND r.policy_revision = q.config_revision
          AND r.settled_at IS NOT NULL) AS last_consumed_at
FROM public.account_llm_quota_summary q;
