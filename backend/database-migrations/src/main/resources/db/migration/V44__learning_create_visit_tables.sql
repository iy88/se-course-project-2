CREATE TABLE public.learning_visit (
    event_id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    course_id uuid NOT NULL,
    content_id uuid NOT NULL,
    section_id uuid,
    visit_id uuid NOT NULL,
    actor_role varchar(16) NOT NULL CHECK (actor_role IN ('STUDENT', 'TEACHER', 'ADMIN')),
    counts_as_student boolean NOT NULL,
    occurred_at timestamptz NOT NULL,
    CONSTRAINT learning_visit_account_visit_key UNIQUE (account_id, visit_id)
);

CREATE INDEX learning_visit_course_students
    ON public.learning_visit (course_id) WHERE counts_as_student;

CREATE INDEX learning_visit_section_students
    ON public.learning_visit (section_id) WHERE counts_as_student AND section_id IS NOT NULL;

CREATE INDEX learning_visit_account_recent
    ON public.learning_visit (account_id, occurred_at DESC);

-- Projection of committed material open facts owned by the material module. The material slice
-- remains the only writer of the fact; this table is the learning aggregate's read model.
CREATE TABLE public.material_open_projection (
    event_id uuid PRIMARY KEY,
    visit_id uuid NOT NULL,
    account_id uuid NOT NULL,
    actor_role varchar(16) NOT NULL CHECK (actor_role IN ('STUDENT', 'TEACHER', 'ADMIN')),
    counts_as_student boolean NOT NULL,
    occurred_at timestamptz NOT NULL,
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    course_id uuid,
    content_id uuid,
    section_id uuid,
    source varchar(16) NOT NULL,
    CONSTRAINT material_open_projection_actor_visit_key UNIQUE (account_id, visit_id, material_id)
);

CREATE INDEX material_open_projection_account_recent
    ON public.material_open_projection (account_id, occurred_at DESC);

CREATE INDEX material_open_projection_material_students
    ON public.material_open_projection (material_id) WHERE counts_as_student;
