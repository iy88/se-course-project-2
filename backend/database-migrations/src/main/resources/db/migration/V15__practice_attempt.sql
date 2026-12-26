-- Each submission references one frozen paper. Selections follow the question order.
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
