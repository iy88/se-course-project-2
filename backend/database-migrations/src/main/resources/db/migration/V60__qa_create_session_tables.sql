-- I03-01 QA sessions, version tree, question attachment bindings, question activity and
-- feedback evidence. External identifiers stay opaque UUIDs and are validated by their owner.

CREATE TABLE public.qa_session (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    origin_type text NOT NULL CHECK (origin_type IN ('DIRECT', 'COURSE', 'SECTION', 'MATERIAL')),
    origin_snapshot jsonb NOT NULL,
    course_id uuid,
    section_id uuid,
    material_version_id uuid,
    active_answer_id uuid,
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
        OR (origin_type = 'MATERIAL' AND material_version_id IS NOT NULL AND section_id IS NULL)
    )
);

CREATE INDEX qa_session_owner_activity
    ON public.qa_session (owner_id, last_activity_at DESC, id DESC)
    WHERE deleted_at IS NULL;
CREATE INDEX qa_session_owner_archived
    ON public.qa_session (owner_id, archived_at)
    WHERE deleted_at IS NULL AND archived_at IS NOT NULL;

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
    CONSTRAINT qa_answer_session_id_key UNIQUE (session_id, id),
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
CREATE INDEX qa_answer_question_versions
    ON public.qa_answer_version (question_version_id, version_no);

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
    session_id uuid NOT NULL REFERENCES public.qa_session (id),
    question_version_id uuid NOT NULL,
    answer_version_id uuid NOT NULL,
    retained_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    citation_ids jsonb NOT NULL DEFAULT '[]'::jsonb,
    CONSTRAINT qa_feedback_evidence_question_fk FOREIGN KEY (session_id, question_version_id)
        REFERENCES public.qa_question_version (session_id, id),
    CONSTRAINT qa_feedback_evidence_answer_fk FOREIGN KEY (session_id, answer_version_id)
        REFERENCES public.qa_answer_version (session_id, id)
);

CREATE INDEX qa_feedback_evidence_session
    ON public.qa_feedback_evidence (session_id);

-- The active pointer is added after the answer table exists and uses the composite session key.
ALTER TABLE public.qa_session
    ADD CONSTRAINT qa_session_active_answer_fk FOREIGN KEY (id, active_answer_id)
        REFERENCES public.qa_answer_version (session_id, id)
        DEFERRABLE INITIALLY DEFERRED;
