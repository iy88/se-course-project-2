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
    accepted_at timestamptz NOT NULL,
    ended_at timestamptz,
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no > 0),
    execution_epoch integer NOT NULL DEFAULT 0 CHECK (execution_epoch >= 0),
    execution_deadline timestamptz,
    UNIQUE (session_id, request_id),
    UNIQUE (id, session_id),
    CHECK (ended_at IS NULL OR ended_at >= accepted_at),
    CHECK ((state IN ('COMPLETED', 'FAILED')) = (ended_at IS NOT NULL)),
    CHECK (state = 'COMPLETED' OR state = 'FAILED' OR stage <> 'TERMINAL'),
    CHECK (execution_deadline IS NULL OR execution_deadline <= generation_deadline),
    CHECK ((stream_attempt_id IS NULL) = (stream_producer_execution_epoch IS NULL))
);

CREATE UNIQUE INDEX qa_generation_one_active
    ON public.qa_generation (session_id)
    WHERE state IN ('QUEUED', 'RUNNING');

CREATE INDEX qa_generation_deadline_due
    ON public.qa_generation (generation_deadline, id)
    WHERE state IN ('QUEUED', 'RUNNING');

CREATE INDEX qa_generation_answer
    ON public.qa_generation (answer_version_id);

CREATE TABLE public.qa_generation_context (
    session_id uuid NOT NULL,
    generation_id uuid NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    question_version_id uuid,
    answer_version_id uuid,
    PRIMARY KEY (generation_id, ordinal),
    FOREIGN KEY (generation_id, session_id) REFERENCES public.qa_generation (id, session_id),
    CHECK ((question_version_id IS NOT NULL) <> (answer_version_id IS NOT NULL))
);

CREATE INDEX qa_generation_context_session
    ON public.qa_generation_context (session_id, generation_id);
