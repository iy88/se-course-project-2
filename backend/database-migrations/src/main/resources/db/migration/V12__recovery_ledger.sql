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
