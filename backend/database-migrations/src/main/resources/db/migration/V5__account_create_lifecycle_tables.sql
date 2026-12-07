CREATE TABLE public.account_invitation (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL CHECK (btrim(email_normalized) <> ''),
    role text NOT NULL CHECK (role IN ('TEACHER', 'ADMIN')),
    inviter_account_id uuid REFERENCES public.account (id),
    invitation_status text NOT NULL CHECK (invitation_status IN ('PENDING', 'ACCEPTED', 'CANCELLED', 'EXPIRED')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    initial_delivery_queued_at timestamptz,
    accepted_at timestamptz,
    accepted_account_id uuid REFERENCES public.account (id),
    CHECK ((role = 'TEACHER') = (inviter_account_id IS NOT NULL)),
    CHECK ((invitation_status = 'ACCEPTED') = (accepted_at IS NOT NULL AND accepted_account_id IS NOT NULL))
);

CREATE UNIQUE INDEX account_invitation_pending_email ON public.account_invitation (email_normalized)
    WHERE invitation_status = 'PENDING';

CREATE TABLE public.teacher_qualification_application (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    source text NOT NULL CHECK (source IN ('SELF_APPLIED', 'ADMIN_CREATED')),
    application_status text NOT NULL CHECK (application_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    statement text,
    rejection_reason text,
    submitted_at timestamptz NOT NULL,
    decided_at timestamptz,
    decided_by uuid REFERENCES public.account (id),
    decided_by_role text CHECK (decided_by_role = 'ADMIN'),
    revision bigint NOT NULL CHECK (revision >= 1),
    CHECK ((source = 'SELF_APPLIED' AND nullif(btrim(statement), '') IS NOT NULL)
        OR (source = 'ADMIN_CREATED' AND statement IS NULL AND application_status = 'APPROVED')),
    CHECK ((application_status = 'REJECTED') = (nullif(btrim(rejection_reason), '') IS NOT NULL)),
    CHECK ((application_status <> 'PENDING') = (decided_at IS NOT NULL AND decided_by IS NOT NULL
        AND decided_by_role IS NOT NULL))
);
CREATE UNIQUE INDEX teacher_application_pending_account ON public.teacher_qualification_application (account_id)
    WHERE application_status = 'PENDING';
CREATE UNIQUE INDEX teacher_application_approved_account ON public.teacher_qualification_application (account_id)
    WHERE application_status = 'APPROVED';
CREATE INDEX teacher_application_order ON public.teacher_qualification_application (application_status, submitted_at, id);
CREATE INDEX teacher_application_history ON public.teacher_qualification_application (account_id, submitted_at, id);

CREATE TABLE public.account_status_change (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    from_account_status text NOT NULL CHECK (from_account_status IN ('ENABLED', 'DISABLED')),
    to_account_status text NOT NULL CHECK (to_account_status IN ('ENABLED', 'DISABLED')),
    actor_id uuid NOT NULL REFERENCES public.account (id),
    actor_role text NOT NULL CHECK (actor_role = 'ADMIN'),
    reason text NOT NULL CHECK (btrim(reason) <> ''),
    occurred_at timestamptz NOT NULL,
    CHECK (from_account_status <> to_account_status)
);

CREATE INDEX account_status_change_timeline ON public.account_status_change (account_id, occurred_at DESC, id DESC);

CREATE TABLE public.identity_change (
    change_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    change_type text NOT NULL CHECK (change_type IN ('ACCOUNT_DISABLED', 'ACCOUNT_ENABLED',
        'QUALIFICATION_APPROVED', 'QUALIFICATION_REJECTED')),
    reason text NOT NULL CHECK (btrim(reason) <> ''),
    occurred_at timestamptz NOT NULL
);
CREATE INDEX identity_change_timeline ON public.identity_change (occurred_at, change_id);

CREATE TABLE public.identity_change_delivery (
    change_id uuid NOT NULL REFERENCES public.identity_change (change_id),
    consumer text NOT NULL CHECK (consumer IN ('COURSE', 'FEEDBACK')),
    delivery_status text NOT NULL DEFAULT 'PENDING' CHECK (delivery_status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED')),
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no > 0),
    execution_epoch integer NOT NULL DEFAULT 0 CHECK (execution_epoch >= 0),
    execution_attempt_id uuid,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    execution_deadline timestamptz,
    completed_at timestamptz,
    last_error_code text,
    PRIMARY KEY (change_id, consumer)
);

CREATE TABLE public.account_avatar_upload (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account (id),
    request_id uuid NOT NULL,
    object_size bigint NOT NULL CHECK (object_size BETWEEN 1 AND 5242880),
    media_type text NOT NULL CHECK (media_type IN ('image/jpeg', 'image/png', 'image/webp')),
    sha256 varchar(64) NOT NULL CHECK (sha256 ~ '^[a-f0-9]{64}$'),
    expires_at timestamptz NOT NULL,
    confirmed_at timestamptz,
    bound_at timestamptz,
    UNIQUE (account_id, request_id),
    CHECK (bound_at IS NULL OR confirmed_at IS NOT NULL)
);

CREATE TABLE public.account_avatar_cleanup (
    id uuid PRIMARY KEY,
    object_key text NOT NULL UNIQUE CHECK (btrim(object_key) <> ''),
    available_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0)
);
CREATE INDEX account_avatar_cleanup_due ON public.account_avatar_cleanup (available_at, id);
