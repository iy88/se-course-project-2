-- Course publication verification scope, frozen input digest, receipt scan fairness and the
-- terminal business-conflict status. Existing rows remain valid and are skipped by cleanup when
-- their exact scope is unknown.

ALTER TABLE public.course_publication
    ADD COLUMN input_digest text CHECK (input_digest IS NULL OR btrim(input_digest) <> ''),
    ADD COLUMN index_scope text CHECK (index_scope IS NULL OR btrim(index_scope) <> ''),
    ADD COLUMN receipt_checked_at timestamptz,
    ADD CONSTRAINT course_publication_scope_needs_digest
        CHECK (index_scope IS NULL OR input_digest IS NOT NULL);

-- Business conflicts terminalise a candidate for resubmission; only verified index failures remain
-- FAILED and retryable. PostgreSQL names inline column checks with a suffix, so locate it first.
DO $$
DECLARE status_check text;
BEGIN
    SELECT conname INTO status_check
    FROM pg_constraint
    WHERE conrelid = 'public.course_publication'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE 'CHECK ((status = ANY%';
    IF status_check IS NOT NULL THEN
        EXECUTE format('ALTER TABLE public.course_publication DROP CONSTRAINT %I', status_check);
    END IF;
END $$;

ALTER TABLE public.course_publication
    ADD CONSTRAINT course_publication_status_check
        CHECK (status IN ('PENDING', 'VERIFIED', 'FAILED', 'SUPERSEDED', 'INVALIDATED'));

CREATE INDEX course_publication_receipt_scan
    ON public.course_publication (receipt_checked_at ASC NULLS FIRST, created_at, content_id)
    WHERE status = 'PENDING';
