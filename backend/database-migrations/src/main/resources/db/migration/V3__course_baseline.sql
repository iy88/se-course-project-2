-- Course authoring, taxonomy, review and publication storage.
-- Tables are owned by the course slice; material/account references are opaque UUIDs.

CREATE TABLE public.course (
    id uuid PRIMARY KEY,
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    current_published_content_id uuid,
    draft_revision bigint NOT NULL DEFAULT 0 CHECK (draft_revision >= 0),
    row_version bigint NOT NULL DEFAULT 0 CHECK (row_version >= 0),
    first_published_at timestamptz,
    publication_epoch bigint NOT NULL DEFAULT 0 CHECK (publication_epoch >= 0),
    publication_status text NOT NULL DEFAULT 'NOT_PUBLISHED'
        CHECK (publication_status IN ('NOT_PUBLISHED', 'PENDING_PUBLICATION', 'PUBLISHED', 'FAILED', 'OFFLINE')),
    last_publication_error text,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX course_created_by ON public.course (created_by);
CREATE INDEX course_publication_status ON public.course (publication_status);

CREATE TABLE public.course_category (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (btrim(name) <> ''),
    normalized_name text NOT NULL CHECK (btrim(normalized_name) <> ''),
    status text NOT NULL CHECK (status IN ('PROPOSED', 'ACTIVE', 'DISABLED')),
    directory_revision bigint NOT NULL DEFAULT 0 CHECK (directory_revision >= 0),
    proposed_for_course_id uuid CONSTRAINT course_category_proposed_course_fk REFERENCES public.course(id),
    sort_order integer NOT NULL DEFAULT 0,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE UNIQUE INDEX course_category_active_name
    ON public.course_category (normalized_name) WHERE status = 'ACTIVE';
CREATE INDEX course_category_status_order ON public.course_category (status, sort_order, id);

CREATE TABLE public.course_tag (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (btrim(name) <> ''),
    normalized_name text NOT NULL CHECK (btrim(normalized_name) <> ''),
    status text NOT NULL CHECK (status IN ('PROPOSED', 'ACTIVE', 'DISABLED')),
    directory_revision bigint NOT NULL DEFAULT 0 CHECK (directory_revision >= 0),
    proposed_for_course_id uuid CONSTRAINT course_tag_proposed_course_fk REFERENCES public.course(id),
    sort_order integer NOT NULL DEFAULT 0,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE UNIQUE INDEX course_tag_active_name
    ON public.course_tag (normalized_name) WHERE status = 'ACTIVE';
CREATE INDEX course_tag_status_order ON public.course_tag (status, sort_order, id);

CREATE TABLE public.course_maintainer (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    account_id uuid NOT NULL,
    granted_by uuid NOT NULL,
    granted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (course_id, account_id)
);

CREATE INDEX course_maintainer_account ON public.course_maintainer (account_id, course_id);

CREATE TABLE public.course_maintainer_event (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    account_id uuid NOT NULL,
    change_type text NOT NULL
        CHECK (change_type IN ('ADDED', 'REMOVED', 'SELF_EXIT', 'ADMIN_ASSIGNED', 'ADMIN_REVOKED')),
    actor_id uuid NOT NULL,
    actor_role text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX course_maintainer_event_course ON public.course_maintainer_event (course_id, occurred_at, id);

CREATE TABLE public.course_content (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    kind text NOT NULL CHECK (kind IN ('DRAFT', 'PUBLISHED')),
    revision bigint NOT NULL CHECK (revision >= 0),
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    intro text NOT NULL DEFAULT '',
    cover_object_key text,
    cover_media_type text CHECK (cover_media_type IS NULL OR cover_media_type IN ('image/png', 'image/jpeg')),
    category_id uuid CONSTRAINT course_content_category_fk REFERENCES public.course_category(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((cover_object_key IS NULL) = (cover_media_type IS NULL)),
    CHECK (cover_object_key IS NULL OR btrim(cover_object_key) <> '')
);

CREATE UNIQUE INDEX course_content_single_draft
    ON public.course_content (course_id) WHERE kind = 'DRAFT';
CREATE INDEX course_content_course ON public.course_content (course_id, kind, revision);

-- The course and its published content reference each other; the circular FK is added after both tables.
ALTER TABLE public.course
    ADD CONSTRAINT course_current_published_content_fk
    FOREIGN KEY (current_published_content_id) REFERENCES public.course_content(id);

CREATE TABLE public.course_chapter (
    id uuid PRIMARY KEY,
    chapter_id uuid NOT NULL,
    content_id uuid NOT NULL REFERENCES public.course_content(id) ON DELETE CASCADE,
    seq integer NOT NULL CHECK (seq >= 0),
    title varchar(120) NOT NULL CHECK (btrim(title) <> ''),
    UNIQUE (content_id, chapter_id),
    UNIQUE (content_id, seq)
);

CREATE TABLE public.course_section (
    id uuid PRIMARY KEY,
    section_id uuid NOT NULL,
    content_id uuid NOT NULL,
    chapter_id uuid NOT NULL,
    seq integer NOT NULL CHECK (seq >= 0),
    title varchar(120) NOT NULL CHECK (btrim(title) <> ''),
    body_markdown text NOT NULL DEFAULT '',
    UNIQUE (content_id, section_id),
    UNIQUE (content_id, chapter_id, seq),
    FOREIGN KEY (content_id, chapter_id) REFERENCES public.course_chapter(content_id, chapter_id) ON DELETE CASCADE
);

CREATE TABLE public.course_binding (
    id uuid PRIMARY KEY,
    content_id uuid NOT NULL REFERENCES public.course_content(id) ON DELETE CASCADE,
    target_type text NOT NULL CHECK (target_type IN ('COURSE', 'SECTION')),
    target_id uuid,
    material_id uuid NOT NULL,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((target_type = 'COURSE' AND target_id IS NULL) OR (target_type = 'SECTION' AND target_id IS NOT NULL)),
    UNIQUE NULLS NOT DISTINCT (content_id, target_type, target_id, material_id)
);

CREATE INDEX course_binding_material ON public.course_binding (material_id, content_id);

CREATE TABLE public.course_section_reference (
    id uuid PRIMARY KEY,
    content_id uuid NOT NULL,
    section_id uuid NOT NULL,
    reference_id uuid NOT NULL,
    logical_file_id uuid NOT NULL,
    material_id uuid NOT NULL,
    display_mode text NOT NULL CHECK (display_mode IN ('IMAGE', 'PDF', 'DOWNLOAD')),
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    UNIQUE (content_id, reference_id),
    UNIQUE (content_id, section_id, ordinal),
    FOREIGN KEY (content_id, section_id) REFERENCES public.course_section(content_id, section_id) ON DELETE CASCADE
);

CREATE TABLE public.course_content_tag (
    id uuid PRIMARY KEY,
    content_id uuid NOT NULL REFERENCES public.course_content(id) ON DELETE CASCADE,
    tag_id uuid NOT NULL REFERENCES public.course_tag(id),
    UNIQUE (content_id, tag_id)
);

CREATE TABLE public.course_category_rename_proposal (
    id uuid PRIMARY KEY,
    content_id uuid NOT NULL REFERENCES public.course_content(id) ON DELETE CASCADE,
    directory_id uuid NOT NULL REFERENCES public.course_category(id),
    expected_directory_revision bigint NOT NULL CHECK (expected_directory_revision >= 0),
    original_name text NOT NULL,
    proposed_name text NOT NULL CHECK (btrim(proposed_name) <> ''),
    proposed_normalized_name text NOT NULL CHECK (btrim(proposed_normalized_name) <> ''),
    UNIQUE (content_id, directory_id)
);

CREATE TABLE public.course_tag_rename_proposal (
    id uuid PRIMARY KEY,
    content_id uuid NOT NULL REFERENCES public.course_content(id) ON DELETE CASCADE,
    directory_id uuid NOT NULL REFERENCES public.course_tag(id),
    expected_directory_revision bigint NOT NULL CHECK (expected_directory_revision >= 0),
    original_name text NOT NULL,
    proposed_name text NOT NULL CHECK (btrim(proposed_name) <> ''),
    proposed_normalized_name text NOT NULL CHECK (btrim(proposed_normalized_name) <> ''),
    UNIQUE (content_id, directory_id)
);

CREATE TABLE public.course_review_request (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    type text NOT NULL CHECK (type IN ('FIRST_PUBLISH', 'UPDATE_PUBLISH', 'PRACTICE_UPDATE', 'REPUBLISH', 'OFFLINE')),
    status text NOT NULL CHECK (status IN ('OPEN', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    target_revision bigint NOT NULL CHECK (target_revision >= 0),
    applicant_id uuid NOT NULL,
    applicant_role text NOT NULL,
    reviewer_id uuid,
    reviewer_role text,
    reason text,
    require_modification boolean NOT NULL DEFAULT false,
    modification_requirement text,
    submitted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    decided_at timestamptz,
    candidate_content_id uuid REFERENCES public.course_content(id),
    publication_content_id uuid REFERENCES public.course_content(id),
    snapshot_id uuid,
    previous_snapshot_id uuid,
    CONSTRAINT course_review_first_publish_no_previous_snapshot
        CHECK (type <> 'FIRST_PUBLISH' OR previous_snapshot_id IS NULL),
    CHECK ((type = 'OFFLINE') = (candidate_content_id IS NULL)),
    CHECK ((status = 'REJECTED' AND reason IS NOT NULL) OR status <> 'REJECTED'),
    CHECK (NOT require_modification OR (status = 'REJECTED' AND modification_requirement IS NOT NULL)),
    CHECK (status = 'OPEN' OR decided_at IS NOT NULL)
);

CREATE UNIQUE INDEX course_review_single_open
    ON public.course_review_request (course_id) WHERE status = 'OPEN';
CREATE INDEX course_review_queue ON public.course_review_request (status, submitted_at, id);
CREATE INDEX course_review_course ON public.course_review_request (course_id, submitted_at DESC, id DESC);
CREATE INDEX course_review_publication_content
    ON public.course_review_request (publication_content_id) WHERE publication_content_id IS NOT NULL;

-- Frozen material versions attached to a course review request for joint review.
-- Material rows stay owned by the material slice; this table only stores opaque identities and
-- the file metadata frozen at submission so the review detail can preview the exact original.

CREATE TABLE public.course_review_material (
    id uuid PRIMARY KEY,
    review_request_id uuid NOT NULL REFERENCES public.course_review_request(id) ON DELETE CASCADE,
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    material_file_id uuid NOT NULL,
    material_version_no integer NOT NULL CHECK (material_version_no > 0),
    material_name varchar(200) NOT NULL CHECK (btrim(material_name) <> ''),
    file_name varchar(255) NOT NULL CHECK (btrim(file_name) <> ''),
    media_type varchar(100) NOT NULL CHECK (btrim(media_type) <> ''),
    size_bytes bigint NOT NULL CHECK (size_bytes >= 0),
    material_upload_state varchar(12) NOT NULL
        CHECK (material_upload_state IN ('ISSUED', 'CONFIRMED', 'REPLACED', 'REMOVED', 'FAILED')),
    material_extraction_state varchar(16) NOT NULL
        CHECK (material_extraction_state IN ('WAITING', 'RUNNING', 'READY', 'FAILED')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT course_review_material_identity UNIQUE (review_request_id, material_id),
    CONSTRAINT course_review_material_version_identity UNIQUE (review_request_id, material_version_id)
);

CREATE INDEX course_review_material_version ON public.course_review_material (material_version_id);

CREATE TABLE public.course_maintenance_item (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    source_review_request_id uuid NOT NULL UNIQUE REFERENCES public.course_review_request(id),
    requirement text NOT NULL CHECK (btrim(requirement) <> ''),
    disposition text CHECK (disposition IN ('SHARED_POOL', 'ADMIN_PENDING', 'ASSIGNED')),
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    assignee_id uuid,
    revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
    progress text,
    conclusion text,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    closed_at timestamptz,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (status <> 'OPEN' OR disposition IS NOT NULL),
    CHECK ((disposition = 'ASSIGNED' AND status = 'OPEN') = (assignee_id IS NOT NULL)),
    CHECK (status <> 'CLOSED' OR (conclusion IS NOT NULL AND closed_at IS NOT NULL
        AND disposition IS NULL AND assignee_id IS NULL))
);

CREATE INDEX course_maintenance_item_queue
    ON public.course_maintenance_item (status, created_at DESC, id);
CREATE INDEX course_maintenance_item_course
    ON public.course_maintenance_item (course_id, status, created_at, id);

CREATE TABLE public.course_maintenance_transfer (
    id uuid PRIMARY KEY,
    item_id uuid NOT NULL REFERENCES public.course_maintenance_item(id) ON DELETE CASCADE,
    from_account_id uuid NOT NULL,
    target_account_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'WITHDRAWN', 'AUTO_CLOSED')),
    requested_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    resolved_at timestamptz,
    close_reason text,
    CHECK (from_account_id <> target_account_id),
    CHECK ((status = 'PENDING' AND resolved_at IS NULL)
        OR (status <> 'PENDING' AND resolved_at IS NOT NULL)),
    CHECK (status <> 'AUTO_CLOSED' OR close_reason IS NOT NULL)
);

CREATE UNIQUE INDEX course_maintenance_transfer_pending
    ON public.course_maintenance_transfer (item_id) WHERE status = 'PENDING';

CREATE TABLE public.course_maintenance_event (
    id uuid PRIMARY KEY,
    item_id uuid NOT NULL REFERENCES public.course_maintenance_item(id) ON DELETE CASCADE,
    seq integer NOT NULL CHECK (seq >= 1),
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    actor_type text NOT NULL CHECK (actor_type IN ('ACCOUNT', 'SYSTEM')),
    actor_id uuid,
    action text NOT NULL,
    from_assignee_id uuid,
    to_assignee_id uuid,
    transfer_id uuid REFERENCES public.course_maintenance_transfer(id),
    target_account_id uuid,
    reason text,
    progress text,
    conclusion text,
    UNIQUE (item_id, seq)
);

CREATE TABLE public.course_snapshot (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    event text NOT NULL CHECK (event IN ('FIRST_PUBLISH', 'UPDATE_PUBLISH', 'PRACTICE_UPDATE', 'REPUBLISH', 'OFFLINE', 'CASCADE_OFFLINE')),
    content_id uuid NOT NULL REFERENCES public.course_content(id),
    published_flag boolean NOT NULL,
    review_request_id uuid UNIQUE REFERENCES public.course_review_request(id),
    taken_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    taken_by uuid NOT NULL
);

CREATE INDEX course_snapshot_course ON public.course_snapshot (course_id, taken_at DESC, id DESC);

-- The review and its snapshots reference each other; the circular FK is added after both tables.
ALTER TABLE public.course_review_request
    ADD CONSTRAINT course_review_previous_snapshot_fk
        FOREIGN KEY (previous_snapshot_id) REFERENCES public.course_snapshot(id) ON DELETE SET NULL;

CREATE INDEX course_review_previous_snapshot
    ON public.course_review_request (previous_snapshot_id)
    WHERE previous_snapshot_id IS NOT NULL;

CREATE TABLE public.course_snapshot_binding (
    id uuid PRIMARY KEY,
    snapshot_id uuid NOT NULL REFERENCES public.course_snapshot(id) ON DELETE CASCADE,
    target_type text NOT NULL CHECK (target_type IN ('COURSE', 'SECTION')),
    target_id uuid,
    material_id uuid NOT NULL,
    material_name_snapshot text NOT NULL,
    material_version_label_snapshot text,
    UNIQUE NULLS NOT DISTINCT (snapshot_id, target_type, target_id, material_id)
);

CREATE TABLE public.course_publication (
    content_id uuid PRIMARY KEY REFERENCES public.course_content(id) ON DELETE CASCADE,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    expected_published_content_id uuid,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    status text NOT NULL
        CHECK (status IN ('PENDING', 'VERIFIED', 'FAILED', 'SUPERSEDED', 'INVALIDATED')),
    attempt bigint NOT NULL DEFAULT 1 CHECK (attempt >= 1),
    failure_code text,
    input_digest text NOT NULL CHECK (btrim(input_digest) <> ''),
    index_scope text CHECK (index_scope IS NULL OR btrim(index_scope) <> ''),
    receipt_checked_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT course_publication_verified_scope CHECK (status <> 'VERIFIED' OR index_scope IS NOT NULL)
);

CREATE INDEX course_publication_course
    ON public.course_publication (course_id, created_at DESC, content_id DESC);
CREATE INDEX course_publication_receipt_scan
    ON public.course_publication (receipt_checked_at ASC NULLS FIRST, created_at, content_id)
    WHERE status = 'PENDING';

-- Course-owned durable receipts for C-17 maintenance commands. The receipt key binds the
-- command to one item and actor, while the fingerprint binds operation and full payload.

CREATE TABLE public.course_maintenance_command_receipt (
    id uuid PRIMARY KEY,
    item_id uuid NOT NULL REFERENCES public.course_maintenance_item(id) ON DELETE CASCADE,
    actor_id uuid NOT NULL,
    idempotency_key varchar(200) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    operation text NOT NULL CHECK (btrim(operation) <> ''),
    payload_fingerprint varchar(71) NOT NULL
        CHECK (payload_fingerprint ~ '^sha256:[a-f0-9]{64}$'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT course_maintenance_command_receipt_key
        UNIQUE (item_id, actor_id, idempotency_key)
);
