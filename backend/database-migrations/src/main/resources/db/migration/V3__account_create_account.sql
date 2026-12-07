CREATE TABLE public.account (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL UNIQUE CHECK (btrim(email_normalized) <> ''),
    display_name text NOT NULL CHECK (btrim(display_name) <> ''),
    password_hash text NOT NULL CHECK (btrim(password_hash) <> ''),
    email_verified_at timestamptz NOT NULL,
    avatar_object_id uuid,
    role text NOT NULL CHECK (role IN ('STUDENT', 'TEACHER', 'ADMIN')),
    teacher_qualification_status text NOT NULL CHECK (teacher_qualification_status IN ('NONE', 'PENDING', 'APPROVED', 'REJECTED')),
    account_status text NOT NULL CHECK (account_status IN ('ENABLED', 'DISABLED')),
    credential_version bigint NOT NULL DEFAULT 1 CHECK (credential_version >= 1),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX account_status_role ON public.account (account_status, role);
CREATE INDEX account_teacher_qualification_status ON public.account (teacher_qualification_status);
