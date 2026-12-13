-- The current projection of an attempt can follow other text rules than the execution that verified it.
-- The execution facts stay unchanged; receipts and recovery describe the current projection.
ALTER TABLE public.search_index_attempt
    ADD COLUMN projection_rules text,
    ADD COLUMN projection_digest text,
    ADD COLUMN projection_document_count integer,
    ADD CONSTRAINT search_attempt_projection_documents CHECK (
        (projection_rules IS NULL AND projection_digest IS NULL AND projection_document_count IS NULL)
        OR (status = 'VERIFIED' AND projection_rules IS NOT NULL
            AND (projection_digest IS NULL) = (projection_document_count IS NULL)
            AND (projection_document_count IS NULL OR projection_document_count >= 0)));
