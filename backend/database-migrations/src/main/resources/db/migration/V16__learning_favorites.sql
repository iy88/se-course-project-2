-- Favorites refer to logical targets so that published replacements remain accessible.
CREATE TABLE public.practice_favorite (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    section_id uuid,
    saved_at timestamptz NOT NULL,
    UNIQUE NULLS NOT DISTINCT (account_id, course_id, section_id)
);
CREATE INDEX practice_favorite_owner ON public.practice_favorite (account_id, saved_at DESC, id DESC);

CREATE TABLE public.course_favorite (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    course_id uuid NOT NULL REFERENCES public.course(id) ON DELETE CASCADE,
    saved_at timestamptz NOT NULL,
    UNIQUE (account_id, course_id)
);
CREATE INDEX course_favorite_owner ON public.course_favorite (account_id, saved_at DESC, id DESC);
