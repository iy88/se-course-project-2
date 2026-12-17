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

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE public.search_embedding_generation (
    generation text PRIMARY KEY CHECK (btrim(generation) <> ''),
    model_id text NOT NULL CHECK (btrim(model_id) <> ''),
    vector_dimensions integer NOT NULL CHECK (vector_dimensions > 0),
    index_name text NOT NULL UNIQUE CHECK (index_name ~ '^[a-z0-9][a-z0-9_-]{0,199}$'),
    generation_status text NOT NULL CHECK (generation_status IN ('PREPARED', 'ACTIVE')),
    activated_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX search_embedding_generation_single_active
    ON public.search_embedding_generation (generation_status)
    WHERE generation_status = 'ACTIVE';

CREATE TABLE public.search_vector_snapshot (
    kind text NOT NULL CHECK (kind IN ('COURSE', 'MATERIAL')),
    subject_id uuid NOT NULL,
    candidate_id uuid NOT NULL,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    model_generation text NOT NULL CHECK (btrim(model_generation) <> ''),
    chunk_key text NOT NULL CHECK (btrim(chunk_key) <> ''),
    input_digest text NOT NULL CHECK (btrim(input_digest) <> ''),
    model_id text NOT NULL CHECK (btrim(model_id) <> ''),
    vector_dimensions integer NOT NULL CHECK (vector_dimensions > 0),
    embedding vector NOT NULL,
    title text NOT NULL,
    text_content text NOT NULL,
    locator jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (kind, subject_id, candidate_id, publication_epoch, model_generation, chunk_key),
    CHECK (vector_dims(embedding) = vector_dimensions)
);

CREATE TABLE public.model_attempt (
    call_id uuid PRIMARY KEY,
    provider text NOT NULL CHECK (btrim(provider) <> ''),
    model text NOT NULL CHECK (btrim(model) <> ''),
    operation text NOT NULL CHECK (operation IN ('EMBEDDING', 'GENERATION', 'RERANK')),
    purpose text NOT NULL CHECK (purpose IN ('SEARCH_QUERY', 'COURSE_INDEX', 'MATERIAL_INDEX')),
    started_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('PREPARED', 'SUCCEEDED', 'FAILED', 'UNKNOWN')),
    latency_ms bigint CHECK (latency_ms >= 0),
    input_count integer CHECK (input_count >= 0),
    dimensions integer CHECK (dimensions > 0),
    tokens_in bigint CHECK (tokens_in >= 0),
    tokens_out bigint CHECK (tokens_out >= 0),
    total_tokens bigint CHECK (total_tokens >= 0),
    provider_request_id text,
    error_code text,
    retry_of_call_id uuid,
    CHECK (operation <> 'EMBEDDING' OR tokens_out IS NULL),
    CHECK (operation <> 'EMBEDDING' OR retry_of_call_id IS NULL OR retry_of_call_id <> call_id)
);

CREATE INDEX model_attempt_started
    ON public.model_attempt (started_at DESC, call_id DESC);

CREATE INDEX model_attempt_model_started
    ON public.model_attempt (provider, model, started_at DESC, call_id DESC);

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

ALTER TABLE public.search_embedding_generation
    DROP CONSTRAINT search_embedding_generation_generation_status_check,
    ADD CONSTRAINT search_embedding_generation_generation_status_check
        CHECK (generation_status IN ('PREPARED', 'ACTIVE', 'RETIRED')),
    ADD CONSTRAINT search_embedding_generation_retired_was_active_check
        CHECK (generation_status <> 'RETIRED' OR activated_at IS NOT NULL);

ALTER TABLE public.search_embedding_generation
    ADD COLUMN index_deleted_at timestamptz,
    ADD CONSTRAINT search_embedding_generation_deleted_is_retired_check
        CHECK (index_deleted_at IS NULL OR generation_status = 'RETIRED');

-- A retired index can be removed out of transaction and must never be activated again.
CREATE FUNCTION public.search_keep_generation_retired() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.generation_status = 'RETIRED'
       AND (NEW.generation_status <> 'RETIRED' OR NEW.index_name <> OLD.index_name
            OR NEW.generation <> OLD.generation) THEN
        RAISE EXCEPTION 'A retired search generation cannot be reused';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER search_keep_generation_retired
    BEFORE UPDATE ON public.search_embedding_generation
    FOR EACH ROW EXECUTE FUNCTION public.search_keep_generation_retired();

ALTER TABLE public.search_embedding_generation
    ADD COLUMN cleanup_after timestamptz,
    ADD COLUMN deployment_target boolean NOT NULL DEFAULT false;

CREATE UNIQUE INDEX search_embedding_generation_one_target
    ON public.search_embedding_generation (deployment_target) WHERE deployment_target;

-- Keep the complete immutable document even when a publication port stops serving an old attempt.
ALTER TABLE public.search_vector_snapshot ADD COLUMN projection_document jsonb;

-- Preserve the original execution facts while exposing the last verified projection to publishers.
ALTER TABLE public.search_index_attempt
    ADD COLUMN projection_generation text,
    ADD COLUMN projection_dimensions integer,
    ADD CONSTRAINT search_attempt_projection_pair CHECK (
        (projection_generation IS NULL AND projection_dimensions IS NULL)
        OR (status = 'VERIFIED' AND projection_generation IS NOT NULL
            AND projection_dimensions IS NOT NULL AND projection_dimensions > 0));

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

-- One index batch is identified by its candidate, model and content. A batch that is sent again can then be
-- recorded as the retry of the call that failed or ended with an unknown result.
ALTER TABLE public.model_attempt ADD COLUMN request_key text;

CREATE INDEX model_attempt_request_key
    ON public.model_attempt (request_key, started_at DESC, call_id DESC)
    WHERE request_key IS NOT NULL;

-- A committed searchable index has one monotonic revision. Readers use it to invalidate rankings
-- without scanning the index tables, so every visibility change advances it in its own transaction.
CREATE TABLE public.search_index_revision (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0)
);

INSERT INTO public.search_index_revision (singleton, revision) VALUES (true, 0);

-- A batch rebuild updates many attempts in separate statements but commits one index version. The
-- transaction-local flag collapses those trigger calls into one revision increment.
CREATE FUNCTION public.search_index_revision_advance() RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
    IF pg_catalog.current_setting('project2.search_index_revision_bumped', true) IS DISTINCT FROM 'on' THEN
        UPDATE public.search_index_revision SET revision = revision + 1 WHERE singleton;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'The search index revision row is missing';
        END IF;
        PERFORM pg_catalog.set_config('project2.search_index_revision_bumped', 'on', true);
    END IF;
END;
$$;

-- New verified attempts and projections changed by a later rebuild are visible immediately.
CREATE FUNCTION public.search_index_revision_after_attempt_insert() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status = 'VERIFIED' THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

CREATE FUNCTION public.search_index_revision_after_attempt_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    -- Batch rebuilds update every verified attempt at once and must advance the revision only once.
    IF EXISTS (
        SELECT 1
        FROM new_rows new_attempt
        JOIN old_rows old_attempt
          ON old_attempt.kind = new_attempt.kind
         AND old_attempt.subject_id = new_attempt.subject_id
         AND old_attempt.candidate_id = new_attempt.candidate_id
         AND old_attempt.publication_epoch = new_attempt.publication_epoch
         AND old_attempt.attempt = new_attempt.attempt
        WHERE (new_attempt.status = 'VERIFIED'
               AND old_attempt.status IS DISTINCT FROM 'VERIFIED')
           OR (old_attempt.status = 'VERIFIED'
               AND new_attempt.status IS DISTINCT FROM 'VERIFIED')
           OR (new_attempt.status = 'VERIFIED'
               AND old_attempt.status = 'VERIFIED'
               AND (new_attempt.projection_generation IS DISTINCT FROM old_attempt.projection_generation
                    OR new_attempt.projection_dimensions IS DISTINCT FROM old_attempt.projection_dimensions
                    OR new_attempt.projection_rules IS DISTINCT FROM old_attempt.projection_rules
                    OR new_attempt.projection_digest IS DISTINCT FROM old_attempt.projection_digest
                    OR new_attempt.projection_document_count IS DISTINCT FROM old_attempt.projection_document_count))
    ) THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

-- Only a newly recorded exact retirement removes a verified scope. A repeated retirement inserts
-- no row and therefore does not advance the revision.
CREATE FUNCTION public.search_index_revision_after_retirement() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    PERFORM public.search_index_revision_advance();
    RETURN NULL;
END;
$$;

-- The active model generation is part of the searchable index identity.
CREATE FUNCTION public.search_index_revision_after_generation_insert() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.generation_status = 'ACTIVE' THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

CREATE FUNCTION public.search_index_revision_after_generation_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    -- A rollover retires the old generation and activates the new one in one transaction; the
    -- switch advances the revision once, when the new generation becomes the active one.
    IF EXISTS (
        SELECT 1
        FROM new_rows new_generation
        JOIN old_rows old_generation ON old_generation.generation = new_generation.generation
        WHERE new_generation.generation_status = 'ACTIVE'
          AND old_generation.generation_status IS DISTINCT FROM 'ACTIVE'
    ) THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER search_index_revision_attempt_insert
    AFTER INSERT ON public.search_index_attempt
    FOR EACH ROW EXECUTE FUNCTION public.search_index_revision_after_attempt_insert();

CREATE TRIGGER search_index_revision_attempt_update
    AFTER UPDATE ON public.search_index_attempt
    REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
    FOR EACH STATEMENT EXECUTE FUNCTION public.search_index_revision_after_attempt_update();

CREATE TRIGGER search_index_revision_retirement_insert
    AFTER INSERT ON public.search_scope_retirement
    FOR EACH ROW EXECUTE FUNCTION public.search_index_revision_after_retirement();

CREATE TRIGGER search_index_revision_generation_insert
    AFTER INSERT ON public.search_embedding_generation
    FOR EACH ROW EXECUTE FUNCTION public.search_index_revision_after_generation_insert();

CREATE TRIGGER search_index_revision_generation_update
    AFTER UPDATE ON public.search_embedding_generation
    REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
    FOR EACH STATEMENT EXECUTE FUNCTION public.search_index_revision_after_generation_update();
