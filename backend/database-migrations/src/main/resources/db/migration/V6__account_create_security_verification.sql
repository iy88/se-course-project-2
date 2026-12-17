CREATE TABLE public.account_email_verification (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL,
    purpose text NOT NULL CHECK (purpose IN ('REGISTER', 'INVITE_TEACHER', 'INVITE_ADMIN', 'PASSWORD_RESET', 'EMAIL_CHANGE')),
    operation_scope varchar(128) NOT NULL,
    invitation_id uuid,
    account_id uuid REFERENCES public.account(id),
    credential_version bigint,
    pair_id uuid,
    side text CHECK (side IN ('OLD', 'NEW')),
    entry_digest varchar(64),
    code_digest varchar(64) NOT NULL,
    protected_code text,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    revoked_at timestamptz,
    failed_attempts integer NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5),
    delivery_attempts integer NOT NULL DEFAULT 0 CHECK (delivery_attempts BETWEEN 0 AND 3),
    next_delivery_at timestamptz NOT NULL,
    delivery_attempt_id uuid,
    delivery_deadline timestamptz,
    delivered_at timestamptz,
    CHECK ((purpose IN ('INVITE_TEACHER', 'INVITE_ADMIN')) = (invitation_id IS NOT NULL)),
    CHECK ((purpose IN ('PASSWORD_RESET', 'EMAIL_CHANGE')) = (account_id IS NOT NULL)),
    CHECK ((account_id IS NULL) = (credential_version IS NULL)),
    CHECK ((purpose = 'EMAIL_CHANGE') = (pair_id IS NOT NULL AND side IS NOT NULL))
);

CREATE UNIQUE INDEX account_verification_one_open_per_side
    ON public.account_email_verification (operation_scope, coalesce(side, ''))
    WHERE consumed_at IS NULL AND revoked_at IS NULL;

CREATE INDEX account_verification_expiry
    ON public.account_email_verification (expires_at);

CREATE TABLE public.account_security_request (
    request_scope varchar(128) NOT NULL,
    operation text NOT NULL,
    key_digest varchar(64) NOT NULL,
    input_digest varchar(64) NOT NULL,
    first_id uuid,
    second_id uuid,
    verification_expires_at timestamptz,
    error_code text,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (request_scope, operation, key_digest)
);

CREATE INDEX account_security_request_expiry ON public.account_security_request (expires_at);

CREATE TABLE public.account_security_audit (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account(id),
    security_operation text NOT NULL CHECK (security_operation IN ('PASSWORD_CHANGE', 'PASSWORD_RESET', 'EMAIL_CHANGE')),
    created_at timestamptz NOT NULL
);

CREATE UNIQUE INDEX account_verification_current_invitation_digest
    ON public.account_email_verification (code_digest)
    WHERE purpose IN ('INVITE_TEACHER', 'INVITE_ADMIN')
      AND consumed_at IS NULL AND revoked_at IS NULL;
