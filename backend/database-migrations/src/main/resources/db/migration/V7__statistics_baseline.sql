-- Learning statistics visits, material-open projection and student question projection.

CREATE TABLE public.learning_visit (
    event_id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    course_id uuid NOT NULL,
    content_id uuid NOT NULL,
    section_id uuid,
    visit_id uuid NOT NULL,
    practice_title text CHECK (practice_title IS NULL OR btrim(practice_title) <> ''),
    actor_role varchar(16) NOT NULL CHECK (actor_role IN ('STUDENT', 'TEACHER', 'ADMIN')),
    counts_as_student boolean NOT NULL,
    occurred_at timestamptz NOT NULL,
    CONSTRAINT learning_visit_practice_not_read CHECK (practice_title IS NULL OR NOT counts_as_student),
    CONSTRAINT learning_visit_account_visit_key UNIQUE (account_id, visit_id)
);

CREATE INDEX learning_visit_practice_recent
    ON public.learning_visit (account_id, course_id, occurred_at DESC, visit_id DESC)
    WHERE practice_title IS NOT NULL;

CREATE INDEX learning_visit_course_students
    ON public.learning_visit (course_id, occurred_at, account_id) WHERE counts_as_student;

CREATE INDEX learning_visit_section_students
    ON public.learning_visit (section_id, occurred_at, account_id)
    WHERE counts_as_student AND section_id IS NOT NULL;

CREATE INDEX learning_visit_activity
    ON public.learning_visit (occurred_at, account_id, section_id) WHERE counts_as_student;

CREATE INDEX learning_visit_account_recent
    ON public.learning_visit (account_id, occurred_at DESC);

-- Projection of committed material open facts owned by the material module. The material slice
-- remains the only writer of the fact; this table is the learning aggregate's read model.
CREATE TABLE public.material_open_projection (
    event_id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    counts_as_student boolean NOT NULL,
    occurred_at timestamptz NOT NULL,
    material_id uuid NOT NULL,
    course_id uuid,
    section_id uuid,
    source varchar(16) NOT NULL
);

CREATE INDEX material_open_projection_account_recent
    ON public.material_open_projection (account_id, occurred_at DESC);

CREATE INDEX material_open_projection_material_students
    ON public.material_open_projection (material_id, occurred_at, account_id) WHERE counts_as_student;

CREATE INDEX material_open_projection_students_activity
    ON public.material_open_projection (occurred_at, account_id) WHERE counts_as_student;

-- Durable cursor for the learning aggregate's material-open projection. The material feed owns
-- the opaque sequence; this singleton row serializes concurrent projectors and advances with
-- the projected rows in one transaction. A database reset truncates this table with the feed.
CREATE TABLE public.material_open_projection_checkpoint (
    checkpoint_id smallint PRIMARY KEY CHECK (checkpoint_id = 1),
    material_open_feed_cursor text CHECK (
        material_open_feed_cursor IS NULL OR btrim(material_open_feed_cursor) <> ''),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

INSERT INTO public.material_open_projection_checkpoint (checkpoint_id, material_open_feed_cursor, updated_at)
VALUES (1, NULL, clock_timestamp());

CREATE TABLE public.student_question_projection (
    event_id uuid PRIMARY KEY,
    session_id uuid NOT NULL,
    question_id uuid NOT NULL,
    account_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    UNIQUE (session_id, question_id)
);

CREATE INDEX student_question_by_time ON public.student_question_projection (occurred_at, account_id);
