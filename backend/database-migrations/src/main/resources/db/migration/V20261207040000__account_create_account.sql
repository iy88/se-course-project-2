CREATE TABLE public.account (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL UNIQUE CHECK (btrim(email_normalized) <> ''),
    display_name text NOT NULL CHECK (btrim(display_name) <> ''),
    password_hash text NOT NULL CHECK (btrim(password_hash) <> ''),
    email_verified_at timestamptz NOT NULL,
    avatar_object_id uuid,
    role text NOT NULL CHECK (role IN ('STUDENT', 'TEACHER', 'ADMIN')),
    qualification_status text NOT NULL CHECK (qualification_status IN ('NONE', 'PENDING', 'APPROVED', 'REJECTED')),
    status text NOT NULL CHECK (status IN ('ENABLED', 'DISABLED')),
    credential_version bigint NOT NULL DEFAULT 1 CHECK (credential_version >= 1),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX account_status_role ON public.account (status, role);
CREATE INDEX account_qualification_status ON public.account (qualification_status);
