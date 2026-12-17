-- I02-01 course authoring, taxonomy, review and publication storage.
-- Tables are owned by the course slice; material/account references are opaque UUIDs.

CREATE TABLE public.course_category (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (btrim(name) <> ''),
    normalized_name text NOT NULL CHECK (btrim(normalized_name) <> ''),
    status text NOT NULL CHECK (status IN ('PROPOSED', 'ACTIVE', 'DISABLED')),
    directory_revision bigint NOT NULL DEFAULT 0 CHECK (directory_revision >= 0),
    proposed_for_course_id uuid,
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
    proposed_for_course_id uuid,
    sort_order integer NOT NULL DEFAULT 0,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE UNIQUE INDEX course_tag_active_name
    ON public.course_tag (normalized_name) WHERE status = 'ACTIVE';
CREATE INDEX course_tag_status_order ON public.course_tag (status, sort_order, id);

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
    category_id uuid,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE UNIQUE INDEX course_content_single_draft
    ON public.course_content (course_id) WHERE kind = 'DRAFT';
CREATE INDEX course_content_course ON public.course_content (course_id, kind, revision);

ALTER TABLE public.course
    ADD CONSTRAINT course_current_published_content_fk
    FOREIGN KEY (current_published_content_id) REFERENCES public.course_content(id);

ALTER TABLE public.course_content
    ADD CONSTRAINT course_content_category_fk
    FOREIGN KEY (category_id) REFERENCES public.course_category(id);

ALTER TABLE public.course_category
    ADD CONSTRAINT course_category_proposed_course_fk
    FOREIGN KEY (proposed_for_course_id) REFERENCES public.course(id);

ALTER TABLE public.course_tag
    ADD CONSTRAINT course_tag_proposed_course_fk
    FOREIGN KEY (proposed_for_course_id) REFERENCES public.course(id);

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
    type text NOT NULL CHECK (type IN ('FIRST_PUBLISH', 'UPDATE_PUBLISH', 'REPUBLISH', 'OFFLINE')),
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
    CHECK ((type = 'OFFLINE') = (candidate_content_id IS NULL)),
    CHECK ((status = 'REJECTED' AND reason IS NOT NULL) OR status <> 'REJECTED'),
    CHECK (NOT require_modification OR (status = 'REJECTED' AND modification_requirement IS NOT NULL)),
    CHECK (status = 'OPEN' OR decided_at IS NOT NULL)
);

CREATE UNIQUE INDEX course_review_single_open
    ON public.course_review_request (course_id) WHERE status = 'OPEN';
CREATE INDEX course_review_queue ON public.course_review_request (status, submitted_at, id);
CREATE INDEX course_review_course ON public.course_review_request (course_id, submitted_at DESC, id DESC);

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

CREATE INDEX course_maintenance_item_queue ON public.course_maintenance_item (status, disposition, updated_at, id);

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
    event text NOT NULL CHECK (event IN ('FIRST_PUBLISH', 'UPDATE_PUBLISH', 'REPUBLISH', 'OFFLINE', 'CASCADE_OFFLINE')),
    content_id uuid NOT NULL REFERENCES public.course_content(id),
    published_flag boolean NOT NULL,
    review_request_id uuid UNIQUE REFERENCES public.course_review_request(id),
    taken_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    taken_by uuid NOT NULL
);

CREATE INDEX course_snapshot_course ON public.course_snapshot (course_id, taken_at DESC, id DESC);

CREATE TABLE public.course_snapshot_binding (
    id uuid PRIMARY KEY,
    snapshot_id uuid NOT NULL REFERENCES public.course_snapshot(id) ON DELETE CASCADE,
    target_type text NOT NULL CHECK (target_type IN ('COURSE', 'SECTION')),
    target_id uuid,
    material_id uuid NOT NULL,
    material_name_snapshot text NOT NULL,
    material_version_label_snapshot text,
    material_version_id_snapshot uuid,
    UNIQUE (snapshot_id, target_type, target_id, material_id)
);

CREATE TABLE public.course_publication (
    content_id uuid PRIMARY KEY REFERENCES public.course_content(id) ON DELETE CASCADE,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    candidate_revision bigint NOT NULL CHECK (candidate_revision >= 0),
    expected_published_content_id uuid,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    status text NOT NULL CHECK (status IN ('PENDING', 'VERIFIED', 'FAILED', 'SUPERSEDED')),
    attempt bigint NOT NULL DEFAULT 1 CHECK (attempt >= 1),
    failure_code text,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX course_publication_course ON public.course_publication (course_id, status, content_id);

-- Course publication verification scope, frozen input digest, receipt scan fairness and the
-- terminal business-conflict status. Existing rows remain valid and are skipped by cleanup when
-- their exact scope is unknown.

ALTER TABLE public.course_publication
    ADD COLUMN input_digest text CHECK (input_digest IS NULL OR btrim(input_digest) <> ''),
    ADD COLUMN index_scope text CHECK (index_scope IS NULL OR btrim(index_scope) <> ''),
    ADD COLUMN receipt_checked_at timestamptz,
    ADD CONSTRAINT course_publication_scope_needs_digest
        CHECK (index_scope IS NULL OR input_digest IS NOT NULL);

-- Business conflicts terminalise a candidate for resubmission; only verified index failures remain
-- FAILED and retryable. PostgreSQL names inline column checks with a suffix, so locate it first.
DO $$
DECLARE status_check text;
BEGIN
    SELECT conname INTO status_check
    FROM pg_constraint
    WHERE conrelid = 'public.course_publication'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE 'CHECK ((status = ANY%';
    IF status_check IS NOT NULL THEN
        EXECUTE format('ALTER TABLE public.course_publication DROP CONSTRAINT %I', status_check);
    END IF;
END $$;

ALTER TABLE public.course_publication
    ADD CONSTRAINT course_publication_status_check
        CHECK (status IN ('PENDING', 'VERIFIED', 'FAILED', 'SUPERSEDED', 'INVALIDATED'));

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
