-- Feedback owns its target evidence snapshot, processing history, and transfer requests.
-- Account, course, and material identifiers are opaque values without cross-slice foreign keys;
-- those relationships stay authoritative in the owning modules and are re-checked through ports.

CREATE TABLE public.feedback (
    feedback_id uuid PRIMARY KEY,
    submitter_id uuid NOT NULL,
    target_type text NOT NULL,
    target_id uuid NOT NULL,
    target_course_id uuid,
    target_content_id uuid,
    target_label text NOT NULL CHECK (btrim(target_label) <> ''),
    target_file_id uuid,
    feedback_type text NOT NULL,
    feedback_description text NOT NULL CHECK (char_length(feedback_description) BETWEEN 1 AND 2000),
    feedback_stage text NOT NULL CHECK (feedback_stage IN ('PENDING', 'IN_PROGRESS', 'REPLIED')),
    feedback_revision bigint NOT NULL CHECK (feedback_revision >= 1),
    assignee_id uuid,
    assignee_name text,
    assignee_role text,
    transfer_reason text,
    initial_assignee_id uuid,
    initial_assignee_name text,
    initial_assignee_role text,
    initial_transfer_reason text,
    concluded_by_id uuid,
    concluded_by_name text,
    concluded_by_role text,
    conclusion_result text,
    conclusion_basis text,
    conclusion_need_revision boolean,
    concluded_at timestamptz,
    accepted_at timestamptz,
    evidence_fingerprint varchar(64) NOT NULL CHECK (evidence_fingerprint ~ '^[a-f0-9]{64}$'),
    submission_idempotency_key varchar(200),
    submission_payload_hash varchar(64) CHECK (submission_payload_hash ~ '^[a-f0-9]{64}$'),
    submitted_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    qa_question_version_id uuid,
    qa_answer_version_id uuid,
    qa_citation_ids uuid[],
    qa_material_ids uuid[],
    CONSTRAINT feedback_assignee_complete CHECK (
        (assignee_id IS NULL) = (assignee_name IS NULL) AND (assignee_id IS NULL) = (assignee_role IS NULL)),
    CONSTRAINT feedback_initial_assignee_complete CHECK (
        (initial_assignee_id IS NULL) = (initial_assignee_name IS NULL)
        AND (initial_assignee_id IS NULL) = (initial_assignee_role IS NULL)
        AND (initial_assignee_id IS NULL) = (initial_transfer_reason IS NOT NULL)),
    CONSTRAINT feedback_conclusion_complete CHECK (
        (feedback_stage <> 'REPLIED' OR concluded_at IS NOT NULL)
        AND (concluded_at IS NULL OR (conclusion_result IS NOT NULL AND conclusion_basis IS NOT NULL
            AND conclusion_need_revision IS NOT NULL AND concluded_by_id IS NOT NULL
            AND concluded_by_name IS NOT NULL AND concluded_by_role IS NOT NULL))),
    CONSTRAINT feedback_submission_receipt_complete CHECK (
        submission_idempotency_key IS NULL OR submission_payload_hash IS NOT NULL),
    CONSTRAINT feedback_submitter_idempotency_key UNIQUE (submitter_id, submission_idempotency_key),
    CONSTRAINT feedback_submitter_evidence_type_key UNIQUE (submitter_id, evidence_fingerprint, feedback_type),
    CONSTRAINT feedback_target_pair CHECK ((target_type, feedback_type) IN (
        ('COURSE', 'COURSE_METADATA'), ('CHAPTER', 'CHAPTER_METADATA'),
        ('SECTION', 'SECTION_CONTENT'), ('MATERIAL', 'MATERIAL_CONTENT'),
        ('ANSWER', 'ANSWER_ERROR'), ('CITATION', 'CITATION_ISSUE'))),
    CONSTRAINT feedback_qa_scope CHECK (CASE WHEN target_type IN ('ANSWER', 'CITATION') THEN
        qa_question_version_id IS NOT NULL AND qa_answer_version_id IS NOT NULL
        AND qa_citation_ids IS NOT NULL AND qa_material_ids IS NOT NULL
        AND array_position(qa_citation_ids, NULL) IS NULL AND array_position(qa_material_ids, NULL) IS NULL
        AND target_course_id IS NULL AND target_content_id IS NULL AND target_file_id IS NULL
        AND (assignee_id IS NULL OR lower(assignee_role) = 'admin')
        AND CASE WHEN target_type = 'ANSWER' THEN target_id = qa_answer_version_id
                 ELSE target_id = ANY(qa_citation_ids) END
    ELSE qa_question_version_id IS NULL AND qa_answer_version_id IS NULL
        AND qa_citation_ids IS NULL AND qa_material_ids IS NULL END)
);

CREATE INDEX feedback_submitter_timeline ON public.feedback (submitter_id, updated_at DESC, feedback_id DESC);
CREATE INDEX feedback_assignee_inbox ON public.feedback (assignee_id, feedback_stage, updated_at DESC)
    WHERE assignee_id IS NOT NULL;
CREATE INDEX feedback_stage_inbox ON public.feedback (feedback_stage, updated_at DESC, feedback_id DESC);
CREATE INDEX feedback_fallback_pool ON public.feedback (updated_at DESC)
    WHERE assignee_id IS NULL AND feedback_stage IN ('PENDING', 'IN_PROGRESS');
CREATE INDEX feedback_submitted_window ON public.feedback (submitted_at);
CREATE INDEX feedback_concluded_window ON public.feedback (concluded_at) WHERE concluded_at IS NOT NULL;

-- The authorized material scope fixed at submission time. Clients may hint at related materials,
-- but only the evidence port decides which ones are stored.
CREATE TABLE public.feedback_related_material (
    related_material_id uuid PRIMARY KEY,
    feedback_id uuid NOT NULL REFERENCES public.feedback (feedback_id),
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    CONSTRAINT feedback_related_material_key UNIQUE (feedback_id, material_id)
);

-- Append-only processing history; disputes are recorded here as their own events.
CREATE TABLE public.feedback_event (
    event_id uuid PRIMARY KEY,
    feedback_id uuid NOT NULL REFERENCES public.feedback (feedback_id),
    event_type text NOT NULL CHECK (event_type IN ('SUBMITTED', 'ACCEPTED', 'CONCLUDED', 'DISPUTED',
        'TRANSFER_REQUESTED', 'TRANSFER_CLOSED', 'ASSIGNED')),
    actor_id uuid NOT NULL,
    actor_name text NOT NULL,
    actor_role text NOT NULL,
    from_stage text CHECK (from_stage IN ('PENDING', 'IN_PROGRESS', 'REPLIED')),
    to_stage text CHECK (to_stage IN ('PENDING', 'IN_PROGRESS', 'REPLIED')),
    event_note varchar(1000),
    event_revision bigint NOT NULL CHECK (event_revision >= 1),
    occurred_at timestamptz NOT NULL
);

CREATE INDEX feedback_event_timeline ON public.feedback_event (feedback_id, occurred_at, event_id);
CREATE INDEX feedback_event_disputes ON public.feedback_event (event_type, occurred_at)
    WHERE event_type = 'DISPUTED';

-- A handler may have at most one open transfer request per feedback.
CREATE TABLE public.feedback_transfer_request (
    request_id uuid PRIMARY KEY,
    feedback_id uuid NOT NULL REFERENCES public.feedback (feedback_id),
    requested_by uuid NOT NULL,
    requested_by_name text NOT NULL,
    requested_by_role text NOT NULL,
    request_reason varchar(1000) NOT NULL CHECK (btrim(request_reason) <> ''),
    requested_at timestamptz NOT NULL,
    closed_at timestamptz,
    closed_by uuid,
    close_outcome text CHECK (close_outcome IN ('TAKEN_OVER', 'REASSIGNED')),
    CHECK ((closed_at IS NULL) = (closed_by IS NULL)),
    CHECK ((closed_at IS NULL) = (close_outcome IS NULL))
);

CREATE UNIQUE INDEX feedback_transfer_request_open ON public.feedback_transfer_request (feedback_id)
    WHERE closed_at IS NULL;
