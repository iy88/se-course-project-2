-- A draft is replaced in place. Review, publication and attempts use immutable copies.
CREATE TABLE public.course_practice (
    id uuid PRIMARY KEY,
    content_id uuid NOT NULL REFERENCES public.course_content(id) ON DELETE CASCADE,
    section_id uuid,
    questions jsonb NOT NULL CHECK (jsonb_typeof(questions) = 'array' AND jsonb_array_length(questions) BETWEEN 1 AND 40),
    FOREIGN KEY (content_id, section_id) REFERENCES public.course_section(content_id, section_id) ON DELETE CASCADE,
    UNIQUE NULLS NOT DISTINCT (content_id, section_id)
);

CREATE TABLE public.practice_attempt (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    version_id uuid NOT NULL REFERENCES public.course_practice(id),
    selections jsonb NOT NULL CHECK (jsonb_typeof(selections) = 'array' AND jsonb_array_length(selections) BETWEEN 1 AND 40),
    correct_count integer NOT NULL CHECK (correct_count BETWEEN 0 AND jsonb_array_length(selections)),
    submitted_at timestamptz NOT NULL
);
CREATE INDEX practice_attempt_owner ON public.practice_attempt (account_id, submitted_at DESC, id DESC);
CREATE INDEX practice_attempt_version ON public.practice_attempt (version_id);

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
