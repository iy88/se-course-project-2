CREATE TABLE public.student_question_projection (
    event_id uuid PRIMARY KEY,
    session_id uuid NOT NULL,
    question_id uuid NOT NULL,
    account_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    UNIQUE (session_id, question_id)
);

CREATE INDEX student_question_by_time ON public.student_question_projection (occurred_at, account_id);
