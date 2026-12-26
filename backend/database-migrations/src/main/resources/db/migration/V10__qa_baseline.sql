-- QA sessions, attachments, generation, stream, citations, LLM trace and cross-slice guards.

CREATE TABLE public.qa_session (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    origin_type text NOT NULL CHECK (origin_type IN ('DIRECT', 'COURSE', 'SECTION', 'PRACTICE', 'MATERIAL')),
    origin_snapshot jsonb NOT NULL,
    course_id uuid,
    section_id uuid,
    material_version_id uuid,
    active_answer_id uuid,
    generated_title varchar(32) CHECK (btrim(generated_title) <> ''),
    title_question_id uuid,
    CONSTRAINT qa_session_title_pair CHECK ((generated_title IS NULL) = (title_question_id IS NULL)),
    history_revision bigint NOT NULL DEFAULT 0 CHECK (history_revision >= 0),
    last_message_delete_revision bigint NOT NULL DEFAULT 0 CHECK (last_message_delete_revision >= 0),
    stream_seq bigint NOT NULL DEFAULT 0 CHECK (stream_seq >= 0),
    last_activity_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    archived_at timestamptz,
    archive_reason text,
    deleted_at timestamptz,
    CONSTRAINT qa_session_archive_pair CHECK ((archived_at IS NULL) = (archive_reason IS NULL)),
    CONSTRAINT qa_session_origin_fields CHECK (
        (origin_type = 'DIRECT' AND course_id IS NULL AND section_id IS NULL AND material_version_id IS NULL)
        OR (origin_type = 'COURSE' AND course_id IS NOT NULL AND section_id IS NULL
            AND material_version_id IS NULL)
        OR (origin_type = 'SECTION' AND course_id IS NOT NULL AND section_id IS NOT NULL
            AND material_version_id IS NULL)
        OR (origin_type = 'PRACTICE' AND course_id IS NOT NULL AND material_version_id IS NULL
            AND origin_snapshot ? 'practice')
        OR (origin_type = 'MATERIAL' AND material_version_id IS NOT NULL AND section_id IS NULL)
    )
);

CREATE INDEX qa_session_owner_activity
    ON public.qa_session (owner_id, last_activity_at DESC, id DESC)
    WHERE deleted_at IS NULL;
CREATE INDEX qa_session_owner_archived
    ON public.qa_session (owner_id, archived_at)
    WHERE deleted_at IS NULL AND archived_at IS NOT NULL;

COMMENT ON COLUMN public.qa_session.last_message_delete_revision IS
    'Monotonic delete watermark checked by SSE before dispatching private batches';
COMMENT ON COLUMN public.qa_session.stream_seq IS
    'Single writer stream sequence updated only by QaMutationPort.nextStreamSeqInTx';

CREATE TABLE public.qa_question_version (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES public.qa_session (id),
    question_id uuid NOT NULL,
    version_no integer NOT NULL CHECK (version_no > 0),
    parent_answer_id uuid,
    prompt_markdown text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    deleted_at timestamptz,
    CONSTRAINT qa_question_session_id_key UNIQUE (session_id, id),
    CONSTRAINT qa_question_logical_version_key UNIQUE (session_id, question_id, version_no)
);

CREATE INDEX qa_question_parent
    ON public.qa_question_version (session_id, parent_answer_id)
    WHERE parent_answer_id IS NOT NULL;
CREATE INDEX qa_question_session_created
    ON public.qa_question_version (session_id, created_at, id);

CREATE TABLE public.qa_answer_version (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES public.qa_session (id),
    question_version_id uuid NOT NULL,
    version_no integer NOT NULL CHECK (version_no > 0),
    state text NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED')),
    failure_code text,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    ended_at timestamptz,
    deleted_at timestamptz,
    -- Null until the first sources batch freezes the course excerpts used for this answer.
    course_evidence jsonb,
    CONSTRAINT qa_answer_course_evidence_array
        CHECK (course_evidence IS NULL OR jsonb_typeof(course_evidence) = 'array'),
    CONSTRAINT qa_answer_session_id_key UNIQUE (session_id, id),
    CONSTRAINT qa_answer_question_scope_key UNIQUE (session_id, question_version_id, id),
    CONSTRAINT qa_answer_question_version_key UNIQUE (question_version_id, version_no),
    CONSTRAINT qa_answer_question_fk FOREIGN KEY (session_id, question_version_id)
        REFERENCES public.qa_question_version (session_id, id),
    CONSTRAINT qa_answer_terminal_pair CHECK (
        (state IN ('QUEUED', 'RUNNING') AND ended_at IS NULL AND failure_code IS NULL)
        OR (state = 'COMPLETED' AND ended_at IS NOT NULL AND failure_code IS NULL)
        OR (state = 'FAILED' AND ended_at IS NOT NULL AND failure_code IS NOT NULL)
    )
);

CREATE INDEX qa_answer_session_state
    ON public.qa_answer_version (session_id, state)
    WHERE deleted_at IS NULL;

-- The active pointer and nested-question parent reference each participate in a cycle; add them
-- after the answer table exists using the composite session keys.
ALTER TABLE public.qa_session
    ADD CONSTRAINT qa_session_title_question_fk FOREIGN KEY (id, title_question_id)
        REFERENCES public.qa_question_version (session_id, id)
        DEFERRABLE INITIALLY DEFERRED,
    ADD CONSTRAINT qa_session_active_answer_fk FOREIGN KEY (id, active_answer_id)
        REFERENCES public.qa_answer_version (session_id, id)
        DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE public.qa_question_version
    ADD CONSTRAINT qa_question_parent_answer_fk FOREIGN KEY (session_id, parent_answer_id)
        REFERENCES public.qa_answer_version (session_id, id) ON DELETE RESTRICT;

CREATE TABLE public.qa_question_attachment (
    session_id uuid NOT NULL,
    question_version_id uuid NOT NULL,
    attachment_id uuid NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    CONSTRAINT qa_question_attachment_pk PRIMARY KEY (question_version_id, ordinal),
    CONSTRAINT qa_question_attachment_unique UNIQUE (question_version_id, attachment_id),
    CONSTRAINT qa_question_attachment_question_fk FOREIGN KEY (session_id, question_version_id)
        REFERENCES public.qa_question_version (session_id, id)
);

CREATE INDEX qa_question_attachment_session
    ON public.qa_question_attachment (session_id, attachment_id);

CREATE TABLE public.qa_question_activity (
    event_id uuid PRIMARY KEY,
    actor_id uuid NOT NULL,
    actor_role_snapshot text NOT NULL,
    counts_as_student boolean NOT NULL,
    session_id uuid NOT NULL REFERENCES public.qa_session (id),
    question_id uuid NOT NULL,
    question_version_id uuid NOT NULL,
    course_id uuid,
    section_id uuid,
    material_version_id uuid,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT qa_question_activity_session_question_key UNIQUE (session_id, question_id),
    CONSTRAINT qa_question_activity_question_fk FOREIGN KEY (session_id, question_version_id)
        REFERENCES public.qa_question_version (session_id, id)
);

CREATE INDEX qa_question_activity_occurred
    ON public.qa_question_activity (occurred_at, event_id);
CREATE INDEX qa_question_activity_actor
    ON public.qa_question_activity (actor_id, occurred_at);

CREATE TABLE public.qa_feedback_evidence (
    feedback_id uuid PRIMARY KEY,
    session_id uuid NOT NULL,
    question_version_id uuid NOT NULL,
    answer_version_id uuid NOT NULL,
    retained_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    citation_ids jsonb NOT NULL DEFAULT '[]'::jsonb,
    CONSTRAINT qa_feedback_evidence_answer_fk FOREIGN KEY (session_id, question_version_id, answer_version_id)
        REFERENCES public.qa_answer_version (session_id, question_version_id, id)
        DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT qa_feedback_evidence_citation_ids_array CHECK (
        jsonb_typeof(citation_ids) = 'array'
        AND NOT jsonb_path_exists(citation_ids, '$[*] ? (@.type() != "string")')
    )
);

CREATE INDEX qa_feedback_evidence_session
    ON public.qa_feedback_evidence (session_id);
CREATE INDEX qa_feedback_evidence_answer
    ON public.qa_feedback_evidence (answer_version_id);

CREATE TABLE public.qa_generation (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL,
    question_version_id uuid NOT NULL,
    answer_version_id uuid NOT NULL UNIQUE,
    actor_id uuid NOT NULL,
    access_level text NOT NULL CHECK (access_level IN ('PENDING_TEACHER', 'STUDENT', 'TEACHER', 'ADMIN')),
    request_id uuid NOT NULL,
    payload_hash text NOT NULL CHECK (btrim(payload_hash) <> ''),
    state text NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED')),
    stage text NOT NULL CHECK (stage IN ('ACCEPTED', 'PLAN', 'QUERY_EMBEDDING', 'RETRIEVAL', 'RERANK',
        'PREPARE', 'GENERATE', 'TERMINAL')),
    stage_revision bigint NOT NULL DEFAULT 0 CHECK (stage_revision >= 0),
    active_model_task_id uuid,
    stream_attempt_id uuid,
    stream_producer_execution_epoch integer CHECK (stream_producer_execution_epoch >= 0),
    committed_batch_no bigint NOT NULL DEFAULT 0 CHECK (committed_batch_no >= 0),
    generation_deadline timestamptz NOT NULL,
    intake_deadline timestamptz,
    scheduled_deadline timestamptz,
    accepted_at timestamptz NOT NULL,
    ended_at timestamptz,
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no > 0),
    execution_epoch integer NOT NULL DEFAULT 0 CHECK (execution_epoch >= 0),
    execution_deadline timestamptz,
    requested_query_rewrite_enabled boolean NOT NULL,
    requested_thinking_level text,
    effective_query_rewrite_enabled boolean NOT NULL,
    effective_thinking_level text NOT NULL,
    options_version text NOT NULL,
    options_fingerprint text NOT NULL,
    UNIQUE (session_id, request_id),
    UNIQUE (id, session_id),
    CONSTRAINT qa_generation_answer_fk FOREIGN KEY (session_id, question_version_id, answer_version_id)
        REFERENCES public.qa_answer_version (session_id, question_version_id, id)
        DEFERRABLE INITIALLY DEFERRED,
    CHECK (ended_at IS NULL OR ended_at >= accepted_at),
    CHECK ((state IN ('COMPLETED', 'FAILED')) = (ended_at IS NOT NULL)),
    CHECK (state = 'COMPLETED' OR state = 'FAILED' OR stage <> 'TERMINAL'),
    CHECK (execution_deadline IS NULL OR execution_deadline <= generation_deadline),
    CHECK ((stream_attempt_id IS NULL) = (stream_producer_execution_epoch IS NULL)),
    CONSTRAINT qa_generation_requested_thinking_level_check CHECK (
        requested_thinking_level IS NULL
        OR requested_thinking_level IN ('OFF', 'LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT qa_generation_effective_thinking_level_check CHECK (
        effective_thinking_level IN ('OFF', 'LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT qa_generation_options_version_check CHECK ((options_version = 'qa-generation-options-v2' OR options_version LIKE 'qa-generation-options-v2:_%')),
    CONSTRAINT qa_generation_options_fingerprint_check CHECK (btrim(options_fingerprint) <> '')
);

CREATE UNIQUE INDEX qa_generation_one_active
    ON public.qa_generation (session_id)
    WHERE state IN ('QUEUED', 'RUNNING');

CREATE INDEX qa_generation_deadline_due
    ON public.qa_generation (generation_deadline, id)
    WHERE state IN ('QUEUED', 'RUNNING');

-- Only the generation identity is durable. Workers re-read the live first turn.
CREATE TABLE public.qa_title_task (
    id uuid PRIMARY KEY,
    generation_id uuid NOT NULL UNIQUE REFERENCES public.qa_generation (id),
    dispatch_no integer NOT NULL CHECK (dispatch_no > 0),
    task_state text NOT NULL CHECK (task_state IN (
        'PENDING', 'CLAIMED', 'SENDING', 'SUCCEEDED', 'SKIPPED', 'FAILED')),
    call_id uuid UNIQUE,
    recover_at timestamptz,
    ended_at timestamptz,
    failure_code text,
    CONSTRAINT qa_title_task_terminal CHECK (
        (task_state IN ('SUCCEEDED', 'SKIPPED', 'FAILED')) = (ended_at IS NOT NULL)
        AND (ended_at IS NULL) = (recover_at IS NOT NULL)),
    CONSTRAINT qa_title_task_failure CHECK ((task_state = 'FAILED') = (failure_code IS NOT NULL)),
    CONSTRAINT qa_title_task_call CHECK (
        (task_state <> 'PENDING' OR call_id IS NULL)
        AND (task_state NOT IN ('CLAIMED', 'SENDING', 'SUCCEEDED') OR call_id IS NOT NULL))
);

CREATE INDEX qa_title_task_due ON public.qa_title_task (recover_at, id) WHERE recover_at IS NOT NULL;

CREATE TABLE public.qa_generation_context (
    session_id uuid NOT NULL,
    generation_id uuid NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    question_version_id uuid,
    answer_version_id uuid,
    PRIMARY KEY (generation_id, ordinal),
    FOREIGN KEY (generation_id, session_id) REFERENCES public.qa_generation (id, session_id),
    CONSTRAINT qa_generation_context_question_fk FOREIGN KEY (session_id, question_version_id)
        REFERENCES public.qa_question_version (session_id, id) ON DELETE RESTRICT,
    CONSTRAINT qa_generation_context_answer_fk FOREIGN KEY (session_id, answer_version_id)
        REFERENCES public.qa_answer_version (session_id, id) ON DELETE RESTRICT,
    CHECK ((question_version_id IS NOT NULL) <> (answer_version_id IS NOT NULL))
);

CREATE INDEX qa_generation_context_session
    ON public.qa_generation_context (session_id, generation_id);

CREATE TABLE public.qa_attachment_object (
    id UUID PRIMARY KEY,
    immutable_key VARCHAR(512) NOT NULL UNIQUE,
    media_type VARCHAR(255) NOT NULL,
    size_bytes BIGINT CHECK (size_bytes IS NULL OR size_bytes > 0),
    checksum VARCHAR(128),
    object_state VARCHAR(20) NOT NULL CHECK (object_state IN
        ('ISSUED', 'STAGED', 'CONFIRMED', 'CLEANUP_PENDING', 'CLEANUP_CLAIMED', 'DELETED')),
    created_at TIMESTAMPTZ NOT NULL,
    derived_execution_epoch UUID,
    derived_put_pending BOOLEAN NOT NULL DEFAULT FALSE,
    delete_retry_at TIMESTAMPTZ,
    CHECK (object_state <> 'STAGED' OR derived_execution_epoch IS NOT NULL),
    CHECK (NOT derived_put_pending OR derived_execution_epoch IS NOT NULL)
);

CREATE INDEX ix_qa_attachment_object_cleanup
    ON public.qa_attachment_object (coalesce(delete_retry_at, created_at), id)
    WHERE object_state IN ('STAGED', 'CLEANUP_PENDING', 'CLEANUP_CLAIMED') OR derived_put_pending;

CREATE TABLE public.qa_attachment (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    object_id UUID NOT NULL UNIQUE REFERENCES public.qa_attachment_object (id),
    filename VARCHAR(255) NOT NULL,
    media_type VARCHAR(255) NOT NULL,
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    stored_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ,
    revoked boolean NOT NULL DEFAULT false,
    object_missing_at TIMESTAMPTZ,
    CONSTRAINT uq_qa_attachment_session_id UNIQUE (session_id, id),
    CONSTRAINT qa_attachment_session_fk FOREIGN KEY (session_id)
        REFERENCES public.qa_session (id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_qa_attachment_expiry CHECK (expires_at > stored_at)
);

ALTER TABLE public.qa_question_attachment
    ADD CONSTRAINT qa_question_attachment_attachment_fk FOREIGN KEY (session_id, attachment_id)
        REFERENCES public.qa_attachment (session_id, id) DEFERRABLE INITIALLY DEFERRED;

CREATE INDEX ix_qa_attachment_session ON public.qa_attachment (session_id);
CREATE INDEX ix_qa_attachment_expiry ON public.qa_attachment (expires_at) WHERE object_missing_at IS NULL;

CREATE TABLE public.qa_attachment_upload (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    issuer_id UUID NOT NULL,
    request_id UUID NOT NULL,
    object_id UUID NOT NULL UNIQUE REFERENCES public.qa_attachment_object (id),
    declared_size BIGINT NOT NULL CHECK (declared_size > 0),
    filename VARCHAR(255) NOT NULL,
    media_type VARCHAR(255) NOT NULL,
    checksum_algorithm VARCHAR(32) NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    spec_hash VARCHAR(64) NOT NULL,
    latest_signature_expiry TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    confirmed_attachment_id UUID REFERENCES public.qa_attachment (id),
    CONSTRAINT uq_qa_attachment_upload_request UNIQUE (issuer_id, session_id, request_id),
    CONSTRAINT ck_qa_attachment_upload_signature_expiry CHECK (latest_signature_expiry > created_at),
    CONSTRAINT qa_attachment_upload_session_fk FOREIGN KEY (session_id)
        REFERENCES public.qa_session (id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT qa_attachment_upload_confirmed_fk FOREIGN KEY (session_id, confirmed_attachment_id)
        REFERENCES public.qa_attachment (session_id, id) ON DELETE RESTRICT
);

CREATE INDEX ix_qa_attachment_upload_expiry
    ON public.qa_attachment_upload (latest_signature_expiry)
    WHERE confirmed_attachment_id IS NULL;

CREATE TABLE public.qa_attachment_extraction (
    id UUID PRIMARY KEY,
    attachment_id UUID NOT NULL REFERENCES public.qa_attachment (id),
    original_checksum VARCHAR(128) NOT NULL,
    extractor_version VARCHAR(64) NOT NULL,
    extraction_status VARCHAR(20) NOT NULL
        CHECK (extraction_status IN ('NOT_EXTRACTED', 'EXTRACTING', 'READY', 'FAILED')),
    attempt INT NOT NULL CHECK (attempt >= 1),
    execution_epoch UUID,
    started_at TIMESTAMPTZ,
    lease_heartbeat_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    failure_code VARCHAR(64),
    retryable BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_qa_attachment_extraction_key
        UNIQUE (attachment_id, original_checksum, extractor_version)
);

CREATE INDEX ix_qa_attachment_extraction_attachment
    ON public.qa_attachment_extraction (attachment_id);

CREATE INDEX ix_qa_attachment_live_epoch
    ON public.qa_attachment_extraction (execution_epoch)
    WHERE extraction_status = 'EXTRACTING';

CREATE TABLE public.qa_attachment_text_segment (
    id UUID PRIMARY KEY,
    extraction_id UUID NOT NULL REFERENCES public.qa_attachment_extraction (id) ON DELETE CASCADE,
    ordinal INT NOT NULL CHECK (ordinal >= 0),
    unit_type VARCHAR(16) NOT NULL,
    unit_ref VARCHAR(200) NOT NULL,
    text TEXT NOT NULL,
    CONSTRAINT uq_qa_attachment_text_segment_ordinal UNIQUE (extraction_id, ordinal)
);

CREATE TABLE public.qa_attachment_image (
    id UUID PRIMARY KEY,
    extraction_id UUID NOT NULL REFERENCES public.qa_attachment_extraction (id) ON DELETE CASCADE,
    ordinal INT NOT NULL CHECK (ordinal >= 0),
    unit_type VARCHAR(16),
    unit_ref VARCHAR(200),
    image_ordinal INT NOT NULL CHECK (image_ordinal >= 0),
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('ORIGINAL', 'DERIVED')),
    media_type VARCHAR(255) NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    object_id UUID NOT NULL REFERENCES public.qa_attachment_object (id),
    CONSTRAINT uq_qa_attachment_image_ordinal UNIQUE (extraction_id, ordinal)
);

CREATE INDEX ix_qa_attachment_image_extraction
    ON public.qa_attachment_image (extraction_id);

CREATE TABLE public.qa_citation (
    citation_id uuid PRIMARY KEY,
    answer_version_id uuid NOT NULL,
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    material_file_id uuid NOT NULL,
    title_snapshot text NOT NULL,
    file_name_snapshot text NOT NULL,
    course_title_snapshot text,
    locator_snapshot jsonb NOT NULL CHECK (jsonb_typeof(locator_snapshot) IN ('array', 'object')),
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    CONSTRAINT qa_citation_answer_id UNIQUE (answer_version_id, citation_id),
    CONSTRAINT qa_citation_answer_fk FOREIGN KEY (answer_version_id)
        REFERENCES public.qa_answer_version (id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT qa_citation_answer_ordinal_unique UNIQUE (answer_version_id, ordinal)
);

CREATE TABLE public.qa_answer_basis (
    answer_version_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    material_id uuid NOT NULL,
    PRIMARY KEY (answer_version_id, material_version_id),
    CONSTRAINT qa_answer_basis_answer_fk FOREIGN KEY (answer_version_id)
        REFERENCES public.qa_answer_version (id) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE public.qa_stream_event (
    session_id uuid NOT NULL,
    seq bigint NOT NULL CHECK (seq > 0),
    event_type text NOT NULL CHECK (event_type IN ('path_changed', 'sources', 'delta',
        'completed', 'failed', 'query_usage_updated', 'session_deleted')),
    answer_version_id uuid,
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (session_id, seq),
    CONSTRAINT qa_stream_event_session_fk FOREIGN KEY (session_id)
        REFERENCES public.qa_session (id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT qa_stream_event_answer_fk FOREIGN KEY (session_id, answer_version_id)
        REFERENCES public.qa_answer_version (session_id, id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT qa_stream_event_delta_contract CHECK (
        event_type <> 'delta' OR (
            payload - ARRAY['answerVersionId', 'channel', 'textAppend'] = '{}'::jsonb
            AND jsonb_typeof(payload->'answerVersionId') = 'string'
            AND payload->>'answerVersionId' = answer_version_id::text
            AND jsonb_typeof(payload->'channel') = 'string'
            AND payload->>'channel' IN ('CONTENT', 'THINKING')
            AND jsonb_typeof(payload->'textAppend') = 'string'
            AND payload->>'textAppend' <> ''
        ) IS TRUE
    )
);

CREATE INDEX qa_stream_event_cleanup
    ON public.qa_stream_event (created_at, session_id, seq);

CREATE TABLE public.qa_stream_batch (
    generation_id uuid NOT NULL,
    attempt_id uuid NOT NULL,
    producer_execution_epoch bigint NOT NULL CHECK (producer_execution_epoch >= 1),
    batch_no bigint NOT NULL CHECK (batch_no >= 1),
    payload_hash text NOT NULL CHECK (btrim(payload_hash) <> ''),
    committed_at timestamptz NOT NULL,
    PRIMARY KEY (generation_id, attempt_id, batch_no),
    CONSTRAINT qa_stream_batch_generation_fk FOREIGN KEY (generation_id)
        REFERENCES public.qa_generation (id) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE public.qa_generation_model_stage (
    task_id uuid PRIMARY KEY,
    item_id uuid NOT NULL,
    generation_id uuid NOT NULL REFERENCES public.qa_generation (id),
    stage_revision bigint NOT NULL CHECK (stage_revision >= 0),
    stage text NOT NULL CONSTRAINT qa_generation_model_stage_stage_check CHECK (stage IN (
        'PLAN', 'QUERY_EMBEDDING', 'RERANK', 'GENERATE')),
    route text NOT NULL CHECK (route IN ('model.query-embedding', 'model.rerank', 'model.generate')),
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no > 0),
    execution_epoch integer NOT NULL CHECK (execution_epoch >= 0),
    task_state text NOT NULL CHECK (task_state IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    fingerprint text CHECK (fingerprint IS NULL OR btrim(fingerprint) <> ''),
    result_ref text CHECK (result_ref IS NULL OR btrim(result_ref) <> ''),
    result_payload jsonb CHECK (result_payload IS NULL OR jsonb_typeof(result_payload) = 'object'),
    failure_code text CHECK (failure_code IS NULL OR btrim(failure_code) <> ''),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    completion_applied_at timestamptz,
    CONSTRAINT qa_generation_model_stage_revision_key UNIQUE (generation_id, stage_revision),
    CONSTRAINT qa_generation_model_stage_task_revision_key UNIQUE (task_id, stage_revision),
    CONSTRAINT qa_generation_model_stage_route_matches_stage CHECK (
        (stage = 'PLAN' AND route = 'model.generate')
        OR (stage = 'QUERY_EMBEDDING' AND route = 'model.query-embedding')
        OR (stage = 'RERANK' AND route = 'model.rerank')
        OR (stage = 'GENERATE' AND route = 'model.generate')),
    CONSTRAINT qa_generation_model_stage_terminal_result CHECK (
        (task_state IN ('SUCCEEDED', 'FAILED')) = (result_ref IS NOT NULL)),
    CONSTRAINT qa_generation_model_stage_failure_code CHECK (
        (task_state = 'FAILED') = (failure_code IS NOT NULL))
);

CREATE INDEX qa_generation_model_stage_generation
    ON public.qa_generation_model_stage (generation_id, stage, stage_revision DESC);

CREATE INDEX qa_generation_model_stage_pending
    ON public.qa_generation_model_stage (task_state, updated_at)
    WHERE task_state IN ('QUEUED', 'RUNNING');

-- K contract: immutable LLM messages with two raw output channels and real-call trace.
CREATE FUNCTION public.qa_llm_text_is_trace_safe(value text) RETURNS boolean
LANGUAGE sql IMMUTABLE STRICT
AS $$
    SELECT value !~* 'data:[a-z0-9.+-]+/[a-z0-9.+-]+;base64,'
       AND value !~* '(x-amz-signature|x-oss-signature|ossaccesskeyid|x-amz-credential|x-oss-credential)='
       AND value !~* '-----BEGIN [A-Z ]*PRIVATE KEY-----'
       AND value !~* '(^|[^A-Za-z0-9+/])(JVBERi0|iVBORw0KGgo|/9j/|UEsDB|R0lGOD)[A-Za-z0-9+/]{32,}'
       AND value !~* ';base64,[A-Za-z0-9+/]{32,}';
$$;

-- One row holds one LLM message; answer output content and thinking have one authoritative store.
CREATE TABLE public.qa_llm_message (
    message_id uuid PRIMARY KEY,
    role text NOT NULL CHECK (role IN ('SYSTEM', 'USER', 'ASSISTANT')),
    message_status text NOT NULL CHECK (message_status IN (
        'PREPARING', 'STREAMING', 'COMPLETED', 'FAILED', 'UNKNOWN')),
    content text NOT NULL DEFAULT '',
    thinking text,
    source text NOT NULL CHECK (source IN (
        'SYSTEM_TEMPLATE', 'APPLICATION_CONTEXT', 'QUESTION_VERSION', 'ANSWER_VERSION',
        'PLAN_OUTPUT', 'TITLE_OUTPUT', 'ASSISTANT_OUTPUT', 'EFFECTIVE_INPUT')),
    source_version_id uuid,
    answer_version_id uuid REFERENCES public.qa_answer_version (id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    sealed_at timestamptz,
    CONSTRAINT qa_llm_message_content_trace_safe CHECK (public.qa_llm_text_is_trace_safe(content)),
    CONSTRAINT qa_llm_message_thinking_trace_safe CHECK (
        thinking IS NULL OR public.qa_llm_text_is_trace_safe(thinking)),
    CONSTRAINT qa_llm_message_role_thinking_pair CHECK (role = 'ASSISTANT' OR thinking IS NULL),
    CONSTRAINT qa_llm_message_thinking_not_empty CHECK (thinking IS NULL OR thinking <> ''),
    CONSTRAINT qa_llm_message_answer_assistant CHECK (
        answer_version_id IS NULL OR role = 'ASSISTANT'),
    CONSTRAINT qa_llm_message_output_source_pair CHECK (
        (answer_version_id IS NOT NULL) = (source = 'ASSISTANT_OUTPUT')),
    CONSTRAINT qa_llm_message_plan_output_assistant CHECK (
        source NOT IN ('PLAN_OUTPUT', 'TITLE_OUTPUT') OR (role = 'ASSISTANT' AND answer_version_id IS NULL)),
    CONSTRAINT qa_llm_message_source_version_pair CHECK (
        answer_version_id IS NULL OR source_version_id IS NULL
        OR source_version_id = answer_version_id),
    CONSTRAINT qa_llm_message_sealed_status_pair CHECK (
        (message_status IN ('COMPLETED', 'FAILED', 'UNKNOWN')) = (sealed_at IS NOT NULL)),
    CONSTRAINT qa_llm_message_completed_has_text CHECK (
        message_status <> 'COMPLETED' OR content <> '' OR thinking IS NOT NULL)
);

-- A new answer version has exactly one original output message; streaming appends to it.
CREATE UNIQUE INDEX qa_llm_message_answer_version
    ON public.qa_llm_message (answer_version_id)
    WHERE answer_version_id IS NOT NULL;
CREATE INDEX qa_llm_message_role_created
    ON public.qa_llm_message (role, created_at, message_id);
CREATE INDEX qa_llm_message_source_version
    ON public.qa_llm_message (source, source_version_id)
    WHERE source_version_id IS NOT NULL;

COMMENT ON TABLE public.qa_llm_message IS
    'Immutable LLM message; answer content/thinking are appended only before sealed_at';
COMMENT ON COLUMN public.qa_llm_message.message_status IS
    'API message lifecycle; COMPLETED/FAILED/UNKNOWN require sealed_at and are then immutable';
COMMENT ON COLUMN public.qa_llm_message.thinking IS
    'Provider thinking original text; NULL when provider returned no thinking';
COMMENT ON COLUMN public.qa_llm_message.content IS
    'Provider content original text; empty string before the first committed content delta';
COMMENT ON COLUMN public.qa_llm_message.source IS
    'Frozen source kind; ASSISTANT_OUTPUT is the authoritative answer output binding';
COMMENT ON COLUMN public.qa_llm_message.source_version_id IS
    'Source version/message identity when not already carried by answer_version_id';

CREATE FUNCTION public.qa_llm_message_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.sealed_at IS NOT NULL THEN
            RAISE EXCEPTION 'sealed QA message is immutable';
        END IF;
        RETURN OLD;
    END IF;
    IF OLD.sealed_at IS NOT NULL THEN
        RAISE EXCEPTION 'sealed QA message is immutable';
    END IF;
    IF NEW.message_id IS DISTINCT FROM OLD.message_id
        OR NEW.role IS DISTINCT FROM OLD.role
        OR NEW.source IS DISTINCT FROM OLD.source
        OR NEW.source_version_id IS DISTINCT FROM OLD.source_version_id
        OR NEW.answer_version_id IS DISTINCT FROM OLD.answer_version_id
        OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'QA message identity and source are immutable';
    END IF;
    IF NEW.content IS NULL
        OR left(NEW.content, char_length(OLD.content)) IS DISTINCT FROM OLD.content THEN
        RAISE EXCEPTION 'QA message content is append-only';
    END IF;
    IF OLD.thinking IS NOT NULL AND (
        NEW.thinking IS NULL
        OR left(NEW.thinking, char_length(OLD.thinking)) IS DISTINCT FROM OLD.thinking
    ) THEN
        RAISE EXCEPTION 'QA message thinking is append-only and cannot be cleared';
    END IF;
    IF NEW.message_status IS DISTINCT FROM OLD.message_status AND NOT (
        (OLD.message_status = 'PREPARING'
            AND NEW.message_status IN ('STREAMING', 'COMPLETED', 'FAILED', 'UNKNOWN'))
        OR (OLD.message_status = 'STREAMING'
            AND NEW.message_status IN ('COMPLETED', 'FAILED', 'UNKNOWN'))
    ) THEN
        RAISE EXCEPTION 'QA message status transition is invalid';
    END IF;
    IF NEW.updated_at < OLD.updated_at THEN
        RAISE EXCEPTION 'QA message updated_at must not move backwards';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER qa_llm_message_guard
    BEFORE UPDATE OR DELETE ON public.qa_llm_message
    FOR EACH ROW EXECUTE FUNCTION public.qa_llm_message_guard();

-- QA side stores only business relation, trace state and output binding; provider, model,
-- purpose, pricing, task/item, timing, retry, usage and failure code stay authoritative in
-- model_attempt keyed by the same call_id (exposed by qa_llm_call_trace).
CREATE TABLE public.qa_llm_call (
    call_id uuid PRIMARY KEY,
    generation_id uuid NOT NULL REFERENCES public.qa_generation (id) ON DELETE RESTRICT,
    stage text NOT NULL CHECK (stage IN ('PLAN', 'QUERY_EMBEDDING', 'RERANK', 'GENERATE', 'TITLE')),
    call_status text NOT NULL DEFAULT 'PREPARED' CHECK (call_status IN (
        'PREPARED', 'OUTBOUND_AUTHORIZED', 'SENT', 'SUCCEEDED', 'FAILED', 'UNKNOWN')),
    output_status text NOT NULL DEFAULT 'NONE' CHECK (output_status IN ('NONE', 'PARTIAL', 'COMPLETE')),
    output_message_id uuid,
    output_bound_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT qa_llm_call_actual_attempt_fk FOREIGN KEY (call_id)
        REFERENCES public.model_attempt (call_id) ON DELETE RESTRICT
        DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT qa_llm_call_output_message_fk FOREIGN KEY (output_message_id)
        REFERENCES public.qa_llm_message (message_id) ON DELETE RESTRICT
        DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT qa_llm_call_output_message_key UNIQUE (output_message_id),
    CONSTRAINT qa_llm_call_output_status_pair CHECK (
        (output_status = 'NONE') = (output_message_id IS NULL)),
    CONSTRAINT qa_llm_call_unsent_no_output CHECK (
        call_status NOT IN ('PREPARED', 'OUTBOUND_AUTHORIZED')
        OR (output_status = 'NONE' AND output_message_id IS NULL AND output_bound_at IS NULL))
);

CREATE INDEX qa_llm_call_generation_stage
    ON public.qa_llm_call (generation_id, stage, created_at, call_id);

CREATE VIEW public.qa_llm_call_trace AS
SELECT c.call_id,
       c.generation_id,
       a.answer_version_id,
       a.task_id,
       a.item_id,
       a.purpose,
       c.stage,
       a.provider,
       a.model,
       a.pricing_version,
       c.call_status AS status,
       c.output_message_id,
       c.output_status,
       a.started_at,
       a.sent_at,
       a.ended_at,
       a.provider_request_id,
       a.error_code AS failure_code,
       a.retry_of_call_id,
       c.output_bound_at,
       c.created_at,
       c.updated_at
FROM public.qa_llm_call c
JOIN public.model_attempt a ON a.call_id = c.call_id;

COMMENT ON VIEW public.qa_llm_call_trace IS
    'Full QaPorts.LlmCall projection joined to the authoritative model_attempt call fact';

CREATE FUNCTION public.qa_llm_call_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.call_id IS DISTINCT FROM OLD.call_id
        OR NEW.generation_id IS DISTINCT FROM OLD.generation_id
        OR NEW.stage IS DISTINCT FROM OLD.stage
        OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'QA call identity and stage are immutable';
    END IF;
    IF NEW.call_status IS DISTINCT FROM OLD.call_status AND NOT (
        (OLD.call_status = 'PREPARED'
            AND NEW.call_status IN ('OUTBOUND_AUTHORIZED', 'SENT', 'SUCCEEDED', 'FAILED', 'UNKNOWN'))
        OR (OLD.call_status = 'OUTBOUND_AUTHORIZED'
            AND NEW.call_status IN ('SENT', 'FAILED', 'UNKNOWN'))
        OR (OLD.call_status = 'SENT'
            AND NEW.call_status IN ('SUCCEEDED', 'FAILED', 'UNKNOWN'))
    ) THEN
        RAISE EXCEPTION 'QA call status transition is invalid';
    END IF;
    IF OLD.output_message_id IS NOT NULL
        AND NEW.output_message_id IS DISTINCT FROM OLD.output_message_id THEN
        RAISE EXCEPTION 'QA call output message is immutable once bound';
    END IF;
    IF OLD.output_bound_at IS NOT NULL
        AND NEW.output_bound_at IS DISTINCT FROM OLD.output_bound_at THEN
        RAISE EXCEPTION 'QA call output bound time is immutable once set';
    END IF;
    IF NEW.output_status IS DISTINCT FROM OLD.output_status AND NOT (
        (OLD.output_status = 'NONE' AND NEW.output_status IN ('PARTIAL', 'COMPLETE'))
        OR (OLD.output_status = 'PARTIAL' AND NEW.output_status = 'COMPLETE')
    ) THEN
        RAISE EXCEPTION 'QA call output status transition is invalid';
    END IF;
    IF NEW.updated_at < OLD.updated_at THEN
        RAISE EXCEPTION 'QA call updated_at must not move backwards';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER qa_llm_call_guard
    BEFORE UPDATE ON public.qa_llm_call
    FOR EACH ROW EXECUTE FUNCTION public.qa_llm_call_guard();

CREATE FUNCTION public.qa_llm_call_output_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.output_message_id IS NULL THEN
        RETURN NEW;
    END IF;
    IF NEW.call_status IN ('PREPARED', 'OUTBOUND_AUTHORIZED') OR NOT EXISTS (
        SELECT 1
        FROM public.model_attempt a
        WHERE a.call_id = NEW.call_id
          AND a.outbound_state = 'SENT'
          AND a.sent_at IS NOT NULL
    ) THEN
        RAISE EXCEPTION 'unsent QA call cannot bind an output message';
    END IF;
    IF NEW.stage = 'GENERATE' THEN
        IF NOT EXISTS (
            SELECT 1
            FROM public.qa_llm_message m
            JOIN public.qa_generation g ON g.id = NEW.generation_id
            WHERE m.message_id = NEW.output_message_id
              AND m.role = 'ASSISTANT'
              AND m.answer_version_id = g.answer_version_id
        ) THEN
            RAISE EXCEPTION 'GENERATE output message must match the generation answer version';
        END IF;
    ELSIF NOT EXISTS (
        SELECT 1
        FROM public.qa_llm_message m
        WHERE m.message_id = NEW.output_message_id
          AND m.role = 'ASSISTANT'
          AND m.answer_version_id IS NULL
    ) THEN
        RAISE EXCEPTION 'internal stage output message must not bind an answer version';
    END IF;
    IF NEW.output_status = 'COMPLETE' AND NOT EXISTS (
        SELECT 1
        FROM public.qa_llm_message m
        WHERE m.message_id = NEW.output_message_id
          AND m.message_status = 'COMPLETED'
          AND m.sealed_at IS NOT NULL
    ) THEN
        RAISE EXCEPTION 'complete QA call output must be a sealed completed message';
    END IF;
    RETURN NEW;
END;
$$;

CREATE CONSTRAINT TRIGGER qa_llm_call_output_binding_guard
    AFTER INSERT OR UPDATE ON public.qa_llm_call
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION public.qa_llm_call_output_guard();

CREATE TABLE public.qa_llm_call_input (
    call_id uuid NOT NULL REFERENCES public.qa_llm_call (call_id) ON DELETE RESTRICT,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    message_id uuid NOT NULL REFERENCES public.qa_llm_message (message_id) ON DELETE RESTRICT,
    PRIMARY KEY (call_id, ordinal),
    CONSTRAINT qa_llm_call_input_message_key UNIQUE (call_id, message_id),
    CONSTRAINT qa_llm_call_input_identity_key UNIQUE (call_id, ordinal, message_id)
);

CREATE INDEX qa_llm_call_input_message
    ON public.qa_llm_call_input (message_id);

-- Ordered object references inside one effective input message. References keep UUID metadata
-- only and intentionally have no survival FK to attachment/material objects (D4).
CREATE TABLE public.qa_llm_call_input_object (
    call_id uuid NOT NULL,
    input_ordinal integer NOT NULL CHECK (input_ordinal >= 0),
    message_id uuid NOT NULL,
    object_ordinal integer NOT NULL CHECK (object_ordinal >= 0),
    content_offset integer NOT NULL CHECK (content_offset >= 0),
    channel text NOT NULL DEFAULT 'CONTENT' CHECK (channel IN ('CONTENT', 'THINKING')),
    object_domain text NOT NULL CHECK (object_domain IN (
        'QA_ATTACHMENT_ORIGINAL', 'QA_ATTACHMENT_IMAGE',
        'MATERIAL_FILE', 'MATERIAL_IMAGE')),
    object_id uuid NOT NULL,
    qa_attachment_object_id uuid,
    attachment_id uuid,
    material_id uuid,
    material_object_id uuid,
    material_version_id uuid,
    material_file_id uuid,
    PRIMARY KEY (call_id, input_ordinal, object_ordinal),
    CONSTRAINT qa_llm_call_input_object_input_fk
        FOREIGN KEY (call_id, input_ordinal, message_id)
        REFERENCES public.qa_llm_call_input (call_id, ordinal, message_id) ON DELETE RESTRICT,
    CONSTRAINT qa_llm_call_input_object_domain_pair CHECK (
        (object_domain IN ('QA_ATTACHMENT_ORIGINAL', 'QA_ATTACHMENT_IMAGE')
            AND qa_attachment_object_id = object_id
            AND attachment_id IS NOT NULL
            AND material_id IS NULL
            AND material_object_id IS NULL
            AND material_version_id IS NULL
            AND material_file_id IS NULL)
        OR (object_domain IN ('MATERIAL_FILE', 'MATERIAL_IMAGE')
            AND material_object_id = object_id
            AND material_id IS NOT NULL
            AND qa_attachment_object_id IS NULL
            AND attachment_id IS NULL
            AND material_version_id IS NOT NULL
            AND material_file_id IS NOT NULL)
    )
);

CREATE INDEX qa_llm_call_input_object_object
    ON public.qa_llm_call_input_object (object_domain, object_id);
CREATE INDEX qa_llm_call_input_object_message
    ON public.qa_llm_call_input_object (message_id, content_offset, object_ordinal);

CREATE FUNCTION public.qa_llm_call_input_object_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    v_content text;
    v_file_version uuid;
    v_file_object uuid;
    v_material_id uuid;
BEGIN
    SELECT m.content INTO v_content
    FROM public.qa_llm_message m
    WHERE m.message_id = NEW.message_id;
    IF v_content IS NULL THEN
        RAISE EXCEPTION 'QA call input object must reference an existing message';
    END IF;
    IF NEW.content_offset > char_length(v_content) THEN
        RAISE EXCEPTION 'QA call input object content offset is outside the message content';
    END IF;
    IF NEW.object_domain IN ('MATERIAL_FILE', 'MATERIAL_IMAGE') THEN
        SELECT f.version_id, f.object_id INTO v_file_version, v_file_object
        FROM public.material_file f
        WHERE f.id = NEW.material_file_id;
        IF v_file_version IS NULL OR v_file_version <> NEW.material_version_id THEN
            RAISE EXCEPTION 'QA call input object material file must belong to the bound material version';
        END IF;
        IF NEW.object_domain = 'MATERIAL_FILE' AND v_file_object IS DISTINCT FROM NEW.object_id THEN
            RAISE EXCEPTION 'QA call input object material file object mismatch';
        END IF;
        SELECT v.material_id INTO v_material_id
        FROM public.material_version v
        WHERE v.id = NEW.material_version_id;
        IF v_material_id IS NULL OR v_material_id IS DISTINCT FROM NEW.material_id THEN
            RAISE EXCEPTION 'QA call input object material version must belong to the bound material';
        END IF;
    ELSIF NEW.object_domain = 'QA_ATTACHMENT_ORIGINAL' THEN
        IF NOT EXISTS (
            SELECT 1 FROM public.qa_attachment a
            WHERE a.id = NEW.attachment_id AND a.object_id = NEW.object_id
        ) THEN
            RAISE EXCEPTION 'QA call input object attachment original mismatch';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER qa_llm_call_input_object_guard
    BEFORE INSERT OR UPDATE ON public.qa_llm_call_input_object
    FOR EACH ROW EXECUTE FUNCTION public.qa_llm_call_input_object_guard();

-- A newly written batch must match the current logical producer. Previously committed
-- batches remain historical when QA binds a new execution epoch.
CREATE FUNCTION public.qa_stream_batch_stream_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.qa_stream_batch b
        WHERE b.generation_id = NEW.generation_id AND b.attempt_id = NEW.attempt_id
          AND b.batch_no = NEW.batch_no
          AND b.producer_execution_epoch = NEW.producer_execution_epoch
    ) THEN
        RETURN NULL;
    END IF;
    PERFORM 1 FROM public.qa_generation g
    WHERE g.id = NEW.generation_id
      AND g.stream_attempt_id = NEW.attempt_id
      AND g.stream_producer_execution_epoch = NEW.producer_execution_epoch
    FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'qa_stream_batch_stream_attempt_mismatch' USING ERRCODE = '23503';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER qa_stream_batch_stream_guard
    AFTER INSERT OR UPDATE OF generation_id, attempt_id, batch_no, producer_execution_epoch
    ON public.qa_stream_batch DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION public.qa_stream_batch_stream_guard();

-- Model receipts retain their logical producer reference independently of QA.
CREATE FUNCTION public.model_completion_receipt_stream_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.qa_generation g WHERE g.id = NEW.generation_id) THEN
        IF NOT EXISTS (
            SELECT 1 FROM public.qa_generation g
            WHERE g.id = NEW.generation_id
              AND g.stream_attempt_id = NEW.attempt_id
              AND g.stream_producer_execution_epoch = NEW.producer_execution_epoch
        ) THEN
            RAISE EXCEPTION 'model_completion_receipt_stream_attempt_mismatch';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER model_completion_receipt_stream_guard
    BEFORE INSERT ON public.model_completion_receipt
    FOR EACH ROW EXECUTE FUNCTION public.model_completion_receipt_stream_guard();

-- Evidence stores a JSON array for the frozen citation list. Validate its elements against
-- the current answer after all writes in the transaction.
CREATE FUNCTION public.qa_feedback_evidence_citations_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    evidence public.qa_feedback_evidence%ROWTYPE;
    citation_text text;
BEGIN
    SELECT * INTO evidence FROM public.qa_feedback_evidence WHERE feedback_id = NEW.feedback_id;
    IF NOT FOUND THEN
        RETURN NULL;
    END IF;
    FOR citation_text IN SELECT jsonb_array_elements_text(evidence.citation_ids) LOOP
        PERFORM 1 FROM public.qa_citation c
        WHERE c.citation_id = citation_text::uuid
          AND c.answer_version_id = evidence.answer_version_id
        FOR KEY SHARE;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'feedback evidence citation must belong to the bound answer version'
                USING ERRCODE = '23503';
        END IF;
    END LOOP;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER qa_feedback_evidence_citations_guard
    AFTER INSERT OR UPDATE OF feedback_id, citation_ids, answer_version_id
    ON public.qa_feedback_evidence DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION public.qa_feedback_evidence_citations_guard();

CREATE FUNCTION public.qa_citation_evidence_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.qa_citation c
        WHERE c.citation_id = OLD.citation_id AND c.answer_version_id = OLD.answer_version_id
    ) AND EXISTS (
        SELECT 1
        FROM public.qa_feedback_evidence e
        CROSS JOIN LATERAL jsonb_array_elements_text(e.citation_ids) AS citation(item)
        WHERE e.answer_version_id = OLD.answer_version_id AND item::uuid = OLD.citation_id
    ) THEN
        RAISE EXCEPTION 'citation is retained by feedback evidence' USING ERRCODE = '23503';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER qa_citation_evidence_guard
    AFTER DELETE OR UPDATE OF citation_id, answer_version_id ON public.qa_citation
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION public.qa_citation_evidence_guard();

-- Feedback owns a snapshot which can be retained independently of QA. If its QA rows are
-- present, the frozen question, answer, citations and materials must agree with QA.
CREATE FUNCTION public.feedback_qa_scope_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    expected_question uuid;
BEGIN
    IF NEW.target_type NOT IN ('ANSWER', 'CITATION') THEN
        RETURN NEW;
    END IF;
    SELECT a.question_version_id INTO expected_question
    FROM public.qa_answer_version a WHERE a.id = NEW.qa_answer_version_id;
    IF FOUND THEN
        IF expected_question IS DISTINCT FROM NEW.qa_question_version_id THEN
            RAISE EXCEPTION 'feedback QA answer must belong to the bound question version';
        END IF;
        IF EXISTS (
            SELECT 1 FROM unnest(NEW.qa_citation_ids) AS citation(id)
            WHERE NOT EXISTS (
                SELECT 1 FROM public.qa_citation c
                WHERE c.citation_id = citation.id AND c.answer_version_id = NEW.qa_answer_version_id
            )
        ) THEN
            RAISE EXCEPTION 'feedback QA citation must belong to the bound answer version';
        END IF;
        IF EXISTS (
            SELECT 1 FROM unnest(NEW.qa_material_ids) AS material(id)
            WHERE NOT EXISTS (
                SELECT 1 FROM public.qa_citation c
                WHERE c.material_id = material.id AND c.answer_version_id = NEW.qa_answer_version_id
            )
        ) THEN
            RAISE EXCEPTION 'feedback QA material must be cited by the bound answer version';
        END IF;
    ELSIF EXISTS (
        SELECT 1 FROM public.qa_question_version q WHERE q.id = NEW.qa_question_version_id
    ) THEN
        RAISE EXCEPTION 'feedback QA answer must belong to the bound question version';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER feedback_qa_scope_guard
    BEFORE INSERT OR UPDATE OF target_type, qa_question_version_id, qa_answer_version_id,
        qa_citation_ids, qa_material_ids
    ON public.feedback
    FOR EACH ROW EXECUTE FUNCTION public.feedback_qa_scope_guard();

-- Statistics projection can be built from accepted question messages without QA activity rows;
-- when an activity row exists, keep event/session/question correspondence.
CREATE FUNCTION public.student_question_projection_activity_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM public.qa_question_activity a WHERE a.event_id = NEW.event_id
    ) THEN
        IF NOT EXISTS (
            SELECT 1 FROM public.qa_question_activity a
            WHERE a.event_id = NEW.event_id
              AND a.session_id = NEW.session_id
              AND a.question_id = NEW.question_id
        ) THEN
            RAISE EXCEPTION 'student question projection must match the question activity';
        END IF;
    ELSIF EXISTS (
        SELECT 1 FROM public.qa_question_activity a
        WHERE a.session_id = NEW.session_id AND a.question_id = NEW.question_id
    ) THEN
        RAISE EXCEPTION 'student question projection must match the question activity identity';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER student_question_projection_activity_guard
    AFTER INSERT OR UPDATE OF event_id, session_id, question_id
    ON public.student_question_projection
    FOR EACH ROW EXECUTE FUNCTION public.student_question_projection_activity_guard();
