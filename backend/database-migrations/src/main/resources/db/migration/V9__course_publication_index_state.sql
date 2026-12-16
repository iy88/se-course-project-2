-- Course publication verification scope, frozen input digest and receipt scan fairness.
-- Existing rows remain valid and are skipped by cleanup when their exact scope is unknown.

ALTER TABLE public.course_publication
    ADD COLUMN input_digest text CHECK (input_digest IS NULL OR btrim(input_digest) <> ''),
    ADD COLUMN index_scope text CHECK (index_scope IS NULL OR btrim(index_scope) <> ''),
    ADD COLUMN receipt_checked_at timestamptz,
    ADD CONSTRAINT course_publication_scope_needs_digest
        CHECK (index_scope IS NULL OR input_digest IS NOT NULL);

CREATE INDEX course_publication_receipt_scan
    ON public.course_publication (receipt_checked_at ASC NULLS FIRST, created_at, content_id)
    WHERE status = 'PENDING';
