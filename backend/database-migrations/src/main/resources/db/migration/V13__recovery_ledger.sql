CREATE TABLE public.qa_recovery_tombstone (
    ledger_seq bigint PRIMARY KEY CHECK (ledger_seq > 0),
    operation_id uuid NOT NULL UNIQUE,
    entry_digest text NOT NULL,
    pg_txid8 xid8 NOT NULL DEFAULT pg_current_xact_id(),
    confirmed boolean NOT NULL DEFAULT false
);

CREATE INDEX qa_recovery_pending ON public.qa_recovery_tombstone (ledger_seq) WHERE NOT confirmed;

CREATE TABLE public.qa_recovery_checkpoint (
    proof_digest text PRIMARY KEY,
    manifest jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

-- Expose only the cluster identity, never the complete control record.
CREATE FUNCTION public.recovery_system_id() RETURNS text
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog
AS $$ SELECT system_identifier::text FROM pg_catalog.pg_control_system() $$;

-- Owner-only commands fence a new epoch before replay. The gate transition and
-- immutable replay receipt have to commit together, including during a retry.
CREATE TABLE project2_maintenance.recovery_session (
    epoch uuid PRIMARY KEY,
    previous_epoch uuid NOT NULL,
    proof text NOT NULL CHECK (proof ~ '^[0-9a-f]{64}$'),
    target pg_lsn NOT NULL,
    system_id text NOT NULL,
    timeline integer NOT NULL,
    operator_name text NOT NULL DEFAULT session_user,
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    applied_head bigint,
    completed_at timestamptz,
    CHECK ((completed_at IS NULL) = (applied_head IS NULL))
);
CREATE UNIQUE INDEX recovery_one_pending ON project2_maintenance.recovery_session ((true))
    WHERE completed_at IS NULL;

CREATE FUNCTION project2_maintenance.guard_replay() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF EXISTS (SELECT FROM project2_maintenance.recovery_session WHERE completed_at IS NULL)
        AND EXISTS (SELECT FROM public.async_runtime_state WHERE gate_state = 'OPEN') THEN
        RAISE EXCEPTION 'recovery replay receipt required';
    END IF;
    RETURN NULL;
END
$$;
CREATE CONSTRAINT TRIGGER recovery_gate_proof AFTER INSERT OR UPDATE ON public.async_runtime_state
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION project2_maintenance.guard_replay();
