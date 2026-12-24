-- A per-generation head serializes course changes. Half-open intervals keep
-- earlier published graphs readable without cloning the entire corpus.
CREATE TABLE public.semantic_corpus (
    model_generation text PRIMARY KEY,
    corpus_revision bigint NOT NULL DEFAULT 0 CHECK (corpus_revision >= 0),
    network_projection_id uuid,
    network_revision bigint,
    minimum_similarity double precision,
    network_algorithm text,
    course_k integer CHECK (course_k BETWEEN 1 AND 64),
    local_k integer CHECK (local_k BETWEEN 1 AND 64),
    cross_k integer CHECK (cross_k BETWEEN 1 AND 64),
    computed_at timestamptz,
    inactive_since timestamptz,
    CHECK (network_revision <= corpus_revision),
    CHECK ((network_projection_id IS NULL) = (network_revision IS NULL)),
    CHECK ((network_projection_id IS NULL) = (computed_at IS NULL))
);

CREATE TABLE public.semantic_vector_value (
    vector_digest text PRIMARY KEY,
    model_generation text NOT NULL REFERENCES public.semantic_corpus,
    dimensions integer NOT NULL CHECK (dimensions > 0),
    embedding vector NOT NULL,
    source_count integer NOT NULL CHECK (source_count > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (vector_dims(embedding) = dimensions AND vector_norm(embedding) > 0),
    UNIQUE (model_generation, vector_digest)
);

CREATE TABLE public.semantic_vector_projection (
    model_generation text NOT NULL REFERENCES public.semantic_corpus,
    valid_from bigint NOT NULL,
    valid_until bigint,
    retired_at timestamptz,
    node_key text NOT NULL,
    course_id uuid NOT NULL,
    content_id uuid NOT NULL,
    publication_epoch bigint NOT NULL,
    section_id uuid,
    chapter_id uuid,
    vector_digest text,
    PRIMARY KEY (model_generation, node_key, valid_from),
    FOREIGN KEY (model_generation, vector_digest) REFERENCES public.semantic_vector_value(model_generation, vector_digest),
    CHECK (valid_until IS NULL OR valid_until > valid_from),
    CHECK ((section_id IS NULL) = (chapter_id IS NULL)),
    CHECK (node_key = CASE WHEN section_id IS NULL THEN 'COURSE:' || course_id
                          ELSE 'SECTION:' || course_id || ':' || section_id END)
);
CREATE UNIQUE INDEX semantic_current_node ON public.semantic_vector_projection(model_generation, node_key)
    WHERE valid_until IS NULL;
CREATE INDEX semantic_course_nodes ON public.semantic_vector_projection(model_generation, course_id, valid_from);

CREATE TABLE public.semantic_network_neighbor (
    network_projection_id uuid NOT NULL,
    neighbor_family text NOT NULL CHECK (neighbor_family IN ('COURSE','SECTION_LOCAL','SECTION_CROSS')),
    source_node_key text NOT NULL,
    target_node_key text NOT NULL,
    rank integer NOT NULL CHECK (rank BETWEEN 1 AND 64),
    similarity double precision NOT NULL CHECK (similarity BETWEEN -1 AND 1),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (network_projection_id, source_node_key, neighbor_family, rank),
    UNIQUE (network_projection_id, source_node_key, target_node_key),
    CHECK (source_node_key <> target_node_key),
    CHECK ((neighbor_family = 'COURSE') = (source_node_key LIKE 'COURSE:%')),
    CHECK ((neighbor_family = 'COURSE') = (target_node_key LIKE 'COURSE:%')),
    CHECK ((neighbor_family = 'SECTION_LOCAL') =
        (split_part(source_node_key, ':', 2) = split_part(target_node_key, ':', 2)))
);
CREATE INDEX semantic_incoming ON public.semantic_network_neighbor(network_projection_id, target_node_key);

-- One row per learner is the atomic profile and published recommendation head.
CREATE TABLE public.semantic_profile (
    account_id uuid PRIMARY KEY,
    model_generation text NOT NULL REFERENCES public.semantic_corpus,
    corpus_revision bigint NOT NULL,
    profile_revision bigint NOT NULL CHECK (profile_revision > 0),
    source_digest text NOT NULL,
    interest_embedding vector NOT NULL CHECK (vector_norm(interest_embedding) > 0),
    last_visit_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    sources jsonb NOT NULL CHECK (jsonb_typeof(sources) = 'array')
);
CREATE TABLE public.semantic_recommendation_item (
    account_id uuid NOT NULL REFERENCES public.semantic_profile ON DELETE CASCADE,
    rank integer NOT NULL CHECK (rank BETWEEN 1 AND 20),
    course_id uuid NOT NULL,
    content_id uuid NOT NULL,
    vector_digest text NOT NULL REFERENCES public.semantic_vector_value,
    similarity double precision NOT NULL CHECK (similarity BETWEEN -1 AND 1),
    reason_course_id uuid NOT NULL,
    reason_content_id uuid NOT NULL,
    reason_section_id uuid NOT NULL,
    PRIMARY KEY (account_id,rank),
    UNIQUE (account_id,course_id),
    CHECK (course_id <> reason_course_id)
);

CREATE INDEX learning_visit_semantic_section_history
    ON public.learning_visit (account_id, occurred_at DESC, visit_id DESC)
    WHERE section_id IS NOT NULL;

CREATE TABLE public.semantic_compute_state (
    task_type text NOT NULL CHECK (task_type IN ('VECTOR', 'NETWORK', 'PERSONAL', 'CORPUS')),
    scope_key text NOT NULL CHECK (scope_key <> ''),
    recovery_epoch uuid NOT NULL,
    dirty_revision bigint NOT NULL DEFAULT 0,
    processed_revision bigint NOT NULL DEFAULT 0,
    active_batch_id uuid,
    pending_batch_id uuid,
    pending_recovery_scan boolean NOT NULL DEFAULT false,
    pending_from_revision bigint,
    pending_to_revision bigint,
    pending_first_dirty_at timestamptz,
    pending_last_dirty_at timestamptz,
    pending_due_at timestamptz,
    pending_hard_due_at timestamptz,
    desired_corpus_generation text,
    desired_corpus_revision bigint CHECK (desired_corpus_revision >= 0),
    PRIMARY KEY (task_type, scope_key),
    CHECK (processed_revision >= 0 AND processed_revision <= dirty_revision),
    CHECK (active_batch_id IS NULL OR active_batch_id <> pending_batch_id),
    CHECK (num_nonnulls(pending_batch_id, pending_from_revision, pending_to_revision,
        pending_first_dirty_at, pending_last_dirty_at, pending_due_at, pending_hard_due_at) IN (0, 7)),
    CHECK (pending_from_revision > 0 AND pending_from_revision <= pending_to_revision
        AND pending_to_revision = dirty_revision),
    CHECK (pending_first_dirty_at <= pending_last_dirty_at AND pending_due_at <= pending_hard_due_at),
    CHECK (desired_corpus_revision IS NULL OR desired_corpus_generation IS NOT NULL)
);

CREATE TABLE public.semantic_compute_batch (
    batch_id uuid PRIMARY KEY,
    task_type text NOT NULL,
    scope_key text NOT NULL,
    recovery_epoch uuid NOT NULL,
    compute_batch_status text NOT NULL CHECK (compute_batch_status IN
        ('PENDING', 'RUNNING', 'READY', 'RETRY_WAIT', 'SUCCEEDED', 'DISCARDED', 'FAILED')),
    captured_from_revision bigint CHECK (captured_from_revision > 0),
    captured_to_revision bigint,
    window_first_dirty_at timestamptz,
    window_last_dirty_at timestamptz,
    window_hard_due_at timestamptz,
    corpus_generation text,
    corpus_revision bigint CHECK (corpus_revision >= 0),
    dispatch_no integer NOT NULL CHECK (dispatch_no >= 0),
    execution_epoch bigint NOT NULL CHECK (execution_epoch >= 0),
    execution_attempt_id uuid,
    attempt_count integer NOT NULL CHECK (attempt_count >= 0),
    attempt_started_at timestamptz,
    attempt_deadline_at timestamptz,
    task_deadline_at timestamptz,
    retry_at timestamptz,
    checkpoint jsonb,
    last_error_code text,
    recovery_scan boolean NOT NULL DEFAULT false,
    retired_at timestamptz,
    FOREIGN KEY (task_type, scope_key) REFERENCES public.semantic_compute_state,
    UNIQUE (task_type, scope_key, batch_id),
    CHECK (captured_from_revision <= captured_to_revision),
    CHECK (num_nonnulls(captured_from_revision, captured_to_revision, window_first_dirty_at,
        window_last_dirty_at, window_hard_due_at, task_deadline_at) IN (0, 6)),
    CHECK (compute_batch_status IN ('PENDING', 'DISCARDED') OR task_deadline_at IS NOT NULL),
    CHECK (compute_batch_status <> 'RUNNING' OR (
        execution_attempt_id IS NOT NULL AND attempt_started_at IS NOT NULL
        AND attempt_deadline_at IS NOT NULL AND attempt_deadline_at <= task_deadline_at)),
    CHECK (compute_batch_status NOT IN ('READY', 'RETRY_WAIT') OR retry_at IS NOT NULL)
);

ALTER TABLE public.semantic_compute_state
    ADD FOREIGN KEY (task_type, scope_key, active_batch_id)
        REFERENCES public.semantic_compute_batch (task_type, scope_key, batch_id)
        DEFERRABLE INITIALLY DEFERRED,
    ADD FOREIGN KEY (task_type, scope_key, pending_batch_id)
        REFERENCES public.semantic_compute_batch (task_type, scope_key, batch_id)
        DEFERRABLE INITIALLY DEFERRED;

CREATE UNIQUE INDEX semantic_compute_batch_one_active
    ON public.semantic_compute_batch (task_type, scope_key)
    WHERE compute_batch_status IN ('RUNNING', 'READY', 'RETRY_WAIT');

CREATE UNIQUE INDEX semantic_compute_batch_one_pending
    ON public.semantic_compute_batch (task_type, scope_key)
    WHERE compute_batch_status = 'PENDING';

CREATE INDEX semantic_compute_pending_due
    ON public.semantic_compute_state (pending_due_at) WHERE pending_batch_id IS NOT NULL;

CREATE TABLE public.semantic_recommend_dispatch_receipt (
    model_generation text NOT NULL,
    corpus_revision bigint NOT NULL CHECK (corpus_revision >= 0),
    account_id uuid NOT NULL,
    batch_id uuid NOT NULL REFERENCES public.semantic_compute_batch,
    registered_at timestamptz NOT NULL,
    PRIMARY KEY (model_generation, corpus_revision, account_id)
);

CREATE INDEX semantic_uncovered_failures ON public.semantic_compute_batch
    (recovery_epoch, task_type, scope_key, captured_to_revision) WHERE compute_batch_status = 'FAILED';
CREATE INDEX semantic_batch_retired ON public.semantic_compute_batch (retired_at, batch_id)
    WHERE compute_batch_status IN ('SUCCEEDED', 'DISCARDED', 'FAILED');
CREATE INDEX semantic_receipt_batch ON public.semantic_recommend_dispatch_receipt (batch_id);
CREATE INDEX semantic_retired_mapping ON public.semantic_vector_projection (retired_at)
    WHERE valid_until IS NOT NULL;
CREATE INDEX semantic_mapping_digest ON public.semantic_vector_projection (vector_digest);
CREATE INDEX semantic_item_digest ON public.semantic_recommendation_item (vector_digest);
CREATE INDEX semantic_mapped_course ON public.semantic_vector_projection (model_generation, course_id)
    WHERE valid_until IS NULL AND section_id IS NULL;

-- Retry only the opaque cache namespace if Redis was unavailable during deletion.
CREATE TABLE public.semantic_cache_eviction (
    namespace_digest text PRIMARY KEY,
    requested_at timestamptz NOT NULL DEFAULT now()
);
