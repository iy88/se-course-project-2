CREATE TABLE public.search_index_attempt (
    kind text NOT NULL CHECK (kind IN ('COURSE', 'MATERIAL')),
    subject_id uuid NOT NULL,
    candidate_id uuid NOT NULL,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    attempt bigint NOT NULL CHECK (attempt >= 1),
    input_digest text NOT NULL CHECK (btrim(input_digest) <> ''),
    expected_published_content_id uuid,
    source_revision bigint,
    file_set_fingerprint text,
    status text NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'RETRY_WAIT', 'VERIFIED', 'FAILED', 'SUPERSEDED')),
    model_generation text,
    vector_dimensions integer CHECK (vector_dimensions > 0),
    index_scope text,
    expected_document_count integer CHECK (expected_document_count >= 0),
    actual_document_count integer CHECK (actual_document_count >= 0),
    verification_digest text,
    failure_code text,
    outcome text CHECK (outcome IN ('VERIFIED', 'RETRYABLE_FAILURE', 'RETRIES_EXHAUSTED', 'SUPERSEDED')),
    next_attempt_at timestamptz,
    started_at timestamptz,
    finished_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (kind, subject_id, candidate_id, publication_epoch, attempt),
    CHECK (outcome IS NULL OR outcome <> 'VERIFIED'
        OR (status = 'VERIFIED' AND model_generation IS NOT NULL AND vector_dimensions > 0
            AND index_scope IS NOT NULL AND verification_digest IS NOT NULL
            AND expected_document_count IS NOT NULL
            AND actual_document_count = expected_document_count))
);

CREATE INDEX search_index_attempt_due
    ON public.search_index_attempt (next_attempt_at, created_at)
    WHERE status IN ('PENDING', 'RETRY_WAIT');

CREATE INDEX search_index_attempt_current
    ON public.search_index_attempt (kind, subject_id, candidate_id, publication_epoch, attempt DESC);

CREATE TABLE public.search_index_retry (
    idempotency_key text PRIMARY KEY CHECK (btrim(idempotency_key) <> ''),
    kind text NOT NULL CHECK (kind IN ('COURSE', 'MATERIAL')),
    subject_id uuid NOT NULL,
    candidate_id uuid NOT NULL,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    attempt bigint NOT NULL CHECK (attempt >= 1),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE public.search_active_scope (
    subject_kind text NOT NULL CHECK (subject_kind IN ('COURSE', 'MATERIAL')),
    subject_id uuid NOT NULL,
    candidate_id uuid NOT NULL,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    attempt bigint NOT NULL CHECK (attempt >= 1),
    model_generation text NOT NULL,
    vector_dimensions integer NOT NULL CHECK (vector_dimensions > 0),
    index_scope text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (subject_kind, subject_id)
);

CREATE TABLE public.search_index_cleanup (
    index_scope text PRIMARY KEY CHECK (btrim(index_scope) <> ''),
    kind text NOT NULL CHECK (kind IN ('COURSE', 'MATERIAL')),
    subject_id uuid NOT NULL,
    candidate_id uuid NOT NULL,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    status text NOT NULL CHECK (status IN ('PENDING', 'DONE', 'FAILED')),
    failure_code text,
    next_attempt_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX search_index_cleanup_due
    ON public.search_index_cleanup (next_attempt_at, created_at)
    WHERE status IN ('PENDING', 'FAILED');
