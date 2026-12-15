-- Committed material open facts. The material slice alone writes them; statistics only reads them.
-- feed_seq keeps a stable committed order for cursor readers and is not exposed through the API.

CREATE TABLE public.material_open_feed_head (
    id smallint PRIMARY KEY,
    last_seq bigint NOT NULL,
    CONSTRAINT material_open_feed_head_single CHECK (id = 1),
    CONSTRAINT material_open_feed_head_non_negative CHECK (last_seq >= 0)
);

INSERT INTO public.material_open_feed_head (id, last_seq) VALUES (1, 0);

CREATE TABLE public.material_open_fact (
    event_id uuid PRIMARY KEY,
    visit_id uuid NOT NULL,
    actor_id uuid NOT NULL,
    actor_role_snapshot varchar(16) NOT NULL,
    counts_as_student boolean NOT NULL,
    occurred_at timestamptz NOT NULL,
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    file_id uuid NOT NULL,
    source varchar(16) NOT NULL,
    course_id uuid,
    content_id uuid,
    section_id uuid,
    feed_seq bigint NOT NULL,
    target_digest varchar(64) NOT NULL,
    CONSTRAINT material_open_fact_actor_visit_unique UNIQUE (actor_id, visit_id),
    CONSTRAINT material_open_fact_feed_seq_unique UNIQUE (feed_seq),
    CONSTRAINT material_open_fact_source_known CHECK (source IN (
        'COURSE_PAGE', 'SECTION_PAGE', 'REFERENCE', 'DIRECT_LINK')),
    CONSTRAINT material_open_fact_course_context CHECK (
        (course_id IS NULL AND content_id IS NULL AND section_id IS NULL)
        OR (course_id IS NOT NULL AND content_id IS NOT NULL))
);

CREATE INDEX material_open_fact_material ON public.material_open_fact (material_id, feed_seq);
CREATE INDEX material_open_fact_actor ON public.material_open_fact (actor_id, occurred_at DESC);
