-- Recovery scans must not pull a retry attempt before its backoff window.
ALTER TABLE public.material_extraction
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp();
