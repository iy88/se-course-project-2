-- The original graded attempt is retained even when the published paper is replaced.
CREATE TABLE public.practice_mistake (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    attempt_id uuid NOT NULL REFERENCES public.practice_attempt(id),
    version_id uuid NOT NULL REFERENCES public.course_practice(id),
    question_index integer NOT NULL CHECK (question_index BETWEEN 0 AND 39),
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot) = 'object' AND snapshot ? 'answer'),
    selection integer NOT NULL CHECK (selection BETWEEN 0 AND 5),
    added_at timestamptz NOT NULL,
    UNIQUE (account_id, version_id, question_index)
);
CREATE INDEX practice_mistake_owner ON public.practice_mistake(account_id, added_at DESC, id DESC);
CREATE INDEX practice_mistake_attempt ON public.practice_mistake(attempt_id);
