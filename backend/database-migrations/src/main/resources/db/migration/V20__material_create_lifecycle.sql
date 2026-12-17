-- Material lifecycle owned by the material slice (I02-02).
-- Status columns carry the object name: this slice never uses a bare status column.

CREATE TABLE public.material (
    id uuid PRIMARY KEY,
    name varchar(200) NOT NULL,
    current_maintainer_id uuid NOT NULL,
    restrict_new_binding boolean NOT NULL DEFAULT false,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    row_version bigint NOT NULL DEFAULT 0,
    source_revision bigint NOT NULL DEFAULT 0,
    CONSTRAINT material_row_version_non_negative CHECK (row_version >= 0),
    CONSTRAINT material_source_revision_non_negative CHECK (source_revision >= 0)
);

CREATE TABLE public.material_version (
    id uuid PRIMARY KEY,
    material_id uuid NOT NULL REFERENCES public.material (id),
    version_no integer NOT NULL,
    version_status varchar(32) NOT NULL,
    version_note varchar(500) NOT NULL DEFAULT '',
    submitted_at timestamptz,
    effective_at timestamptz,
    file_set_fingerprint varchar(64),
    withdrawn_at timestamptz,
    withdraw_reason text,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    row_version bigint NOT NULL DEFAULT 0,
    CONSTRAINT material_version_no_positive CHECK (version_no > 0),
    CONSTRAINT material_version_status_known CHECK (version_status IN (
        'EDITING', 'PENDING_REVIEW', 'APPROVED_PENDING_PUBLICATION', 'AVAILABLE',
        'SUPERSEDED', 'REJECTED', 'WITHDRAWN', 'OFF_SHELF')),
    CONSTRAINT material_version_identity UNIQUE (material_id, version_no),
    CONSTRAINT material_version_material_identity UNIQUE (id, material_id)
);

CREATE UNIQUE INDEX material_version_single_candidate ON public.material_version (material_id)
    WHERE version_status IN ('PENDING_REVIEW', 'APPROVED_PENDING_PUBLICATION');

CREATE UNIQUE INDEX material_version_single_available ON public.material_version (material_id)
    WHERE version_status = 'AVAILABLE';

CREATE INDEX material_version_material ON public.material_version (material_id, version_no DESC);

CREATE TABLE public.material_object (
    id uuid PRIMARY KEY,
    object_key text NOT NULL,
    object_status varchar(20) NOT NULL,
    media_type varchar(100),
    size_bytes bigint,
    checksum varchar(128),
    checksum_algorithm varchar(20),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_object_key_unique UNIQUE (object_key),
    CONSTRAINT material_object_status_known CHECK (object_status IN (
        'ISSUED', 'CONFIRMED', 'CLEANUP_PENDING', 'DELETED')),
    CONSTRAINT material_object_size_non_negative CHECK (size_bytes IS NULL OR size_bytes >= 0)
);

CREATE TABLE public.material_upload_ticket (
    id uuid PRIMARY KEY,
    object_id uuid NOT NULL REFERENCES public.material_object (id),
    issuer_id uuid NOT NULL,
    scope_kind varchar(20) NOT NULL,
    scope_id uuid NOT NULL,
    request_id uuid NOT NULL,
    file_name varchar(255) NOT NULL,
    declared_size bigint NOT NULL,
    media_type varchar(100) NOT NULL,
    declared_checksum varchar(128),
    checksum_algorithm varchar(20),
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_upload_ticket_scope_known CHECK (scope_kind IN ('MATERIAL_VERSION')),
    CONSTRAINT material_upload_ticket_size_positive CHECK (declared_size > 0),
    CONSTRAINT material_upload_ticket_request_unique UNIQUE (issuer_id, scope_kind, scope_id, request_id)
);

CREATE TABLE public.material_file (
    id uuid PRIMARY KEY,
    version_id uuid NOT NULL REFERENCES public.material_version (id),
    upload_id uuid NOT NULL,
    object_id uuid,
    file_name varchar(255) NOT NULL,
    media_type varchar(100) NOT NULL,
    size_bytes bigint NOT NULL,
    checksum varchar(128),
    upload_status varchar(12) NOT NULL,
    extraction_status varchar(16) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_file_upload_unique UNIQUE (upload_id),
    CONSTRAINT material_file_object_unique UNIQUE (object_id),
    CONSTRAINT material_file_upload_status_known CHECK (upload_status IN (
        'ISSUED', 'CONFIRMED', 'REPLACED', 'REMOVED', 'FAILED')),
    CONSTRAINT material_file_extraction_status_known CHECK (extraction_status IN (
        'WAITING', 'RUNNING', 'READY', 'FAILED')),
    CONSTRAINT material_file_size_non_negative CHECK (size_bytes >= 0)
);

CREATE UNIQUE INDEX material_file_single_active ON public.material_file (version_id)
    WHERE upload_status IN ('ISSUED', 'CONFIRMED', 'FAILED');

CREATE INDEX material_file_version ON public.material_file (version_id);

CREATE TABLE public.material_review (
    id uuid PRIMARY KEY,
    version_id uuid NOT NULL REFERENCES public.material_version (id),
    review_decision varchar(12) NOT NULL,
    reason text,
    visible_reason_summary text,
    reviewer_id uuid NOT NULL,
    reviewer_role varchar(16) NOT NULL,
    decided_at timestamptz NOT NULL,
    CONSTRAINT material_review_version_unique UNIQUE (version_id),
    CONSTRAINT material_review_decision_known CHECK (review_decision IN ('APPROVED', 'REJECTED'))
);

CREATE TABLE public.material_feedback_revision (
    candidate_version_id uuid PRIMARY KEY,
    feedback_id uuid NOT NULL,
    material_id uuid NOT NULL,
    submission_order integer NOT NULL,
    CONSTRAINT material_feedback_revision_order_positive CHECK (submission_order > 0),
    CONSTRAINT material_feedback_revision_version_owner FOREIGN KEY (candidate_version_id, material_id)
        REFERENCES public.material_version (id, material_id),
    CONSTRAINT material_feedback_revision_submission_unique
        UNIQUE (feedback_id, material_id, submission_order)
);

CREATE TABLE public.material_create_request (
    issuer_id uuid NOT NULL,
    request_id uuid NOT NULL,
    request_digest varchar(64) NOT NULL,
    material_id uuid NOT NULL REFERENCES public.material (id),
    version_id uuid NOT NULL REFERENCES public.material_version (id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_create_request_identity PRIMARY KEY (issuer_id, request_id)
);

CREATE TABLE public.material_change_log (
    id uuid PRIMARY KEY,
    material_id uuid NOT NULL REFERENCES public.material (id),
    change_type varchar(32) NOT NULL,
    actor_id uuid NOT NULL,
    actor_role varchar(16) NOT NULL,
    before_value varchar(200),
    after_value varchar(200),
    reason text,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_change_log_type_known CHECK (change_type IN (
        'MAINTAINER_CHANGED', 'RESTRICTION_ENABLED', 'RESTRICTION_DISABLED',
        'RESTRICTION_AUTO_RELEASED', 'TAKEDOWN_TARGET_CHANGED', 'CANDIDATE_AUTO_WITHDRAWN'))
);

CREATE INDEX material_change_log_material ON public.material_change_log (material_id, occurred_at DESC);

-- Frozen extraction results. A version freezes exactly one confirmed file per version.

CREATE TABLE public.material_extraction (
    id uuid PRIMARY KEY,
    material_version_id uuid NOT NULL REFERENCES public.material_version (id),
    material_id uuid NOT NULL,
    source_file_set_fingerprint varchar(64) NOT NULL,
    attempt integer NOT NULL DEFAULT 0,
    extraction_status varchar(12) NOT NULL,
    extractor_name varchar(64),
    extractor_version varchar(64),
    block_count integer,
    char_count integer,
    content_hash varchar(64),
    started_at timestamptz,
    finished_at timestamptz,
    failure_reason text,
    dispatch_no integer NOT NULL DEFAULT 0,
    execution_epoch integer NOT NULL DEFAULT 0,
    deadline_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_extraction_attempt_positive CHECK (attempt >= 0),
    CONSTRAINT material_extraction_status_known CHECK (extraction_status IN (
        'WAITING', 'RUNNING', 'READY', 'FAILED')),
    CONSTRAINT material_extraction_attempt_identity UNIQUE (material_version_id, attempt),
    CONSTRAINT material_extraction_dispatch_non_negative CHECK (dispatch_no >= 0),
    CONSTRAINT material_extraction_execution_non_negative CHECK (execution_epoch >= 0)
);

CREATE INDEX material_extraction_version ON public.material_extraction (material_version_id, attempt DESC);

CREATE TABLE public.material_extraction_block (
    id bigserial PRIMARY KEY,
    extraction_id uuid NOT NULL REFERENCES public.material_extraction (id),
    ordinal integer NOT NULL,
    unit_type varchar(12) NOT NULL,
    unit_ref varchar(200) NOT NULL,
    file_id uuid NOT NULL,
    object_id uuid NOT NULL,
    text text,
    CONSTRAINT material_extraction_block_ordinal_positive CHECK (ordinal > 0),
    CONSTRAINT material_extraction_block_unit_type_known CHECK (unit_type IN (
        'SLIDE', 'PAGE', 'PARAGRAPH', 'SHEET', 'CELL', 'FILE_NAME')),
    CONSTRAINT material_extraction_block_ordinal_unique UNIQUE (extraction_id, ordinal)
);

CREATE INDEX material_extraction_block_unit ON public.material_extraction_block (extraction_id, unit_type);
CREATE INDEX material_extraction_block_ref ON public.material_extraction_block (extraction_id, file_id, unit_ref);

CREATE TABLE public.material_extraction_image (
    id uuid PRIMARY KEY,
    extraction_id uuid NOT NULL REFERENCES public.material_extraction (id),
    attempt integer NOT NULL,
    file_id uuid NOT NULL,
    source_object_id uuid NOT NULL,
    derived_object_id uuid,
    unit_ref varchar(200) NOT NULL,
    image_ordinal integer NOT NULL,
    kind varchar(24) NOT NULL,
    media_type varchar(100) NOT NULL,
    checksum varchar(128),
    CONSTRAINT material_extraction_image_ordinal_positive CHECK (image_ordinal > 0),
    CONSTRAINT material_extraction_image_identity UNIQUE (
        extraction_id, attempt, file_id, unit_ref, image_ordinal)
);

CREATE TABLE public.material_extraction_block_image (
    block_id bigint NOT NULL REFERENCES public.material_extraction_block (id),
    image_id uuid NOT NULL REFERENCES public.material_extraction_image (id),
    file_id uuid NOT NULL,
    attempt integer NOT NULL,
    relation_type varchar(24) NOT NULL,
    ordinal integer NOT NULL,
    CONSTRAINT material_extraction_block_image_relation_known CHECK (relation_type IN (
        'EXPLICIT', 'CAPTION', 'NEARBY_TEXT', 'LOCATION', 'DIRECTORY', 'ADJACENT_PAGE')),
    CONSTRAINT material_extraction_block_image_identity UNIQUE (block_id, image_id)
);

-- Takedown requests: one open request per material, impact snapshot confirmed by fingerprint.

CREATE TABLE public.material_takedown_request (
    id uuid PRIMARY KEY,
    material_id uuid NOT NULL REFERENCES public.material (id),
    target_version_id uuid NOT NULL REFERENCES public.material_version (id),
    requested_by uuid NOT NULL,
    takedown_status varchar(12) NOT NULL,
    reason text NOT NULL,
    impact_fingerprint varchar(64),
    impact_snapshot jsonb,
    impact_confirmed_version_id uuid REFERENCES public.material_version (id),
    impact_confirmed_at timestamptz,
    reviewer_id uuid,
    reviewer_role varchar(16),
    decided_at timestamptz,
    decision_reason text,
    decided_version_id uuid REFERENCES public.material_version (id),
    auto_withdrawn_version_id uuid REFERENCES public.material_version (id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_takedown_status_known CHECK (takedown_status IN (
        'OPEN', 'APPROVED', 'REJECTED', 'WITHDRAWN'))
);

CREATE UNIQUE INDEX material_takedown_single_open ON public.material_takedown_request (material_id)
    WHERE takedown_status = 'OPEN';

CREATE INDEX material_takedown_material ON public.material_takedown_request (material_id, created_at DESC);

-- Committed material open facts. The material slice alone writes them; statistics only reads them.
-- feed_seq keeps a stable committed order for cursor readers and is not exposed through the API.

CREATE TABLE public.material_open_feed_head (
    id smallint PRIMARY KEY,
    last_seq bigint NOT NULL,
    CONSTRAINT material_open_feed_head_single CHECK (id = 1),
    CONSTRAINT material_open_feed_head_non_negative CHECK (last_seq >= 0)
);

INSERT INTO public.material_open_feed_head (id, last_seq) VALUES (1, 0);

CREATE TABLE public.material_open_fact (
    event_id uuid PRIMARY KEY,
    visit_id uuid NOT NULL,
    actor_id uuid NOT NULL,
    actor_role_snapshot varchar(16) NOT NULL,
    counts_as_student boolean NOT NULL,
    occurred_at timestamptz NOT NULL,
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    file_id uuid NOT NULL,
    source varchar(16) NOT NULL,
    course_id uuid,
    content_id uuid,
    section_id uuid,
    feed_seq bigint NOT NULL,
    target_digest varchar(64) NOT NULL,
    CONSTRAINT material_open_fact_actor_visit_unique UNIQUE (actor_id, visit_id),
    CONSTRAINT material_open_fact_feed_seq_unique UNIQUE (feed_seq),
    CONSTRAINT material_open_fact_source_known CHECK (source IN (
        'COURSE_PAGE', 'SECTION_PAGE', 'REFERENCE', 'DIRECT_LINK')),
    CONSTRAINT material_open_fact_course_context CHECK (
        (course_id IS NULL AND content_id IS NULL AND section_id IS NULL)
        OR (course_id IS NOT NULL AND content_id IS NOT NULL))
);

CREATE INDEX material_open_fact_material ON public.material_open_fact (material_id, feed_seq);
CREATE INDEX material_open_fact_actor ON public.material_open_fact (actor_id, occurred_at DESC);

-- Recovery scans must not pull a retry attempt before its backoff window.
ALTER TABLE public.material_extraction
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp();

-- The material service validates these user inputs against deployment-specific limits.
ALTER TABLE public.material ALTER COLUMN name TYPE text;
ALTER TABLE public.material_version ALTER COLUMN version_note TYPE text;
ALTER TABLE public.material_upload_ticket ALTER COLUMN file_name TYPE text;
ALTER TABLE public.material_file ALTER COLUMN file_name TYPE text;

-- Image references include the original file name and a "file=" prefix.
ALTER TABLE public.material_extraction_block ALTER COLUMN unit_ref TYPE text;
ALTER TABLE public.material_extraction_image ALTER COLUMN unit_ref TYPE text;

-- Publication receipt outcomes become queryable material version states.
-- Failed publication stays retryable by an administrator; invalidated publication needs resubmission.

ALTER TABLE public.material_version
    DROP CONSTRAINT material_version_status_known,
    ADD CONSTRAINT material_version_status_known CHECK (version_status IN (
        'EDITING', 'PENDING_REVIEW', 'APPROVED_PENDING_PUBLICATION',
        'PUBLICATION_FAILED', 'PUBLICATION_INVALIDATED', 'AVAILABLE',
        'SUPERSEDED', 'REJECTED', 'WITHDRAWN', 'OFF_SHELF'));

DROP INDEX public.material_version_single_candidate;

CREATE UNIQUE INDEX material_version_single_candidate ON public.material_version (material_id)
    WHERE version_status IN ('PENDING_REVIEW', 'APPROVED_PENDING_PUBLICATION', 'PUBLICATION_FAILED');
