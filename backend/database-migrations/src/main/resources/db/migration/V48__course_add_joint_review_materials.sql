-- Frozen material versions attached to a course review request for joint review.
-- Material rows stay owned by the material slice; this table only stores opaque identities and
-- the file metadata frozen at submission so the review detail can preview the exact original.

CREATE TABLE public.course_review_material (
    id uuid PRIMARY KEY,
    review_request_id uuid NOT NULL REFERENCES public.course_review_request(id) ON DELETE CASCADE,
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    material_file_id uuid NOT NULL,
    material_version_no integer NOT NULL CHECK (material_version_no > 0),
    material_name varchar(200) NOT NULL CHECK (btrim(material_name) <> ''),
    file_name varchar(255) NOT NULL CHECK (btrim(file_name) <> ''),
    media_type varchar(100) NOT NULL CHECK (btrim(media_type) <> ''),
    size_bytes bigint NOT NULL CHECK (size_bytes >= 0),
    material_upload_state varchar(12) NOT NULL
        CHECK (material_upload_state IN ('ISSUED', 'CONFIRMED', 'REPLACED', 'REMOVED', 'FAILED')),
    material_extraction_state varchar(16) NOT NULL
        CHECK (material_extraction_state IN ('WAITING', 'RUNNING', 'READY', 'FAILED')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT course_review_material_identity UNIQUE (review_request_id, material_id),
    CONSTRAINT course_review_material_version_identity UNIQUE (review_request_id, material_version_id)
);

CREATE INDEX course_review_material_version ON public.course_review_material (material_version_id);
