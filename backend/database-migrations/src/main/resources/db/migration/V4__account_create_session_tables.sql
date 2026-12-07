CREATE TABLE public.session_guard (
    session_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES public.account(id),
    token_digest varchar(64) NOT NULL UNIQUE,
    csrf_digest varchar(64) NOT NULL,
    credential_version bigint NOT NULL CHECK (credential_version >= 1),
    issued_at timestamptz NOT NULL,
    absolute_expires_at timestamptz NOT NULL CHECK (absolute_expires_at > issued_at)
);

CREATE INDEX session_guard_account_id ON public.session_guard (account_id);

CREATE TABLE public.session_revocation (
    session_id uuid PRIMARY KEY REFERENCES public.session_guard(session_id) ON DELETE CASCADE,
    revoked_at timestamptz NOT NULL
);
