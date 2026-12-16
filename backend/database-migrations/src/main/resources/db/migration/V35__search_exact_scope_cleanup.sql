CREATE TABLE public.search_scope_retirement (
    index_scope text PRIMARY KEY CHECK (btrim(index_scope) <> ''),
    kind text NOT NULL CHECK (kind IN ('COURSE', 'MATERIAL')),
    subject_id uuid NOT NULL,
    candidate_id uuid NOT NULL,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    retired_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE public.search_index_cleanup
    ADD COLUMN cleanup_attempt bigint NOT NULL DEFAULT 1 CHECK (cleanup_attempt >= 1);

ALTER TABLE public.search_index_cleanup
    DROP CONSTRAINT IF EXISTS search_index_cleanup_status_check;
ALTER TABLE public.search_index_cleanup
    ADD CONSTRAINT search_index_cleanup_status_check
    CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED'));

CREATE INDEX search_index_cleanup_running
    ON public.search_index_cleanup (updated_at)
    WHERE status = 'RUNNING';
