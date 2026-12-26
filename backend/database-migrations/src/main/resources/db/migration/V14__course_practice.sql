-- A draft is replaced in place. Review, publication and attempts use immutable copies.
CREATE TABLE public.course_practice (
    id uuid PRIMARY KEY,
    content_id uuid NOT NULL REFERENCES public.course_content(id) ON DELETE CASCADE,
    section_id uuid,
    questions jsonb NOT NULL CHECK (jsonb_typeof(questions) = 'array' AND jsonb_array_length(questions) BETWEEN 1 AND 40),
    FOREIGN KEY (content_id, section_id) REFERENCES public.course_section(content_id, section_id) ON DELETE CASCADE,
    UNIQUE NULLS NOT DISTINCT (content_id, section_id)
);
