-- Frozen extraction results. A version freezes exactly one confirmed file per version.

CREATE TABLE public.material_extraction (
    id uuid PRIMARY KEY,
    material_version_id uuid NOT NULL REFERENCES public.material_version (id),
    material_id uuid NOT NULL,
    source_file_set_fingerprint varchar(64) NOT NULL,
    attempt integer NOT NULL DEFAULT 0,
    extraction_status varchar(12) NOT NULL,
    extractor_name varchar(64),
    extractor_version varchar(64),
    block_count integer,
    char_count integer,
    content_hash varchar(64),
    started_at timestamptz,
    finished_at timestamptz,
    failure_reason text,
    dispatch_no integer NOT NULL DEFAULT 0,
    execution_epoch integer NOT NULL DEFAULT 0,
    deadline_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_extraction_attempt_positive CHECK (attempt >= 0),
    CONSTRAINT material_extraction_status_known CHECK (extraction_status IN (
        'WAITING', 'RUNNING', 'READY', 'FAILED')),
    CONSTRAINT material_extraction_attempt_identity UNIQUE (material_version_id, attempt),
    CONSTRAINT material_extraction_dispatch_non_negative CHECK (dispatch_no >= 0),
    CONSTRAINT material_extraction_execution_non_negative CHECK (execution_epoch >= 0)
);

CREATE INDEX material_extraction_version ON public.material_extraction (material_version_id, attempt DESC);

CREATE TABLE public.material_extraction_block (
    id bigserial PRIMARY KEY,
    extraction_id uuid NOT NULL REFERENCES public.material_extraction (id),
    ordinal integer NOT NULL,
    unit_type varchar(12) NOT NULL,
    unit_ref varchar(200) NOT NULL,
    file_id uuid NOT NULL,
    object_id uuid NOT NULL,
    text text,
    CONSTRAINT material_extraction_block_ordinal_positive CHECK (ordinal > 0),
    CONSTRAINT material_extraction_block_unit_type_known CHECK (unit_type IN (
        'SLIDE', 'PAGE', 'PARAGRAPH', 'SHEET', 'CELL', 'FILE_NAME')),
    CONSTRAINT material_extraction_block_ordinal_unique UNIQUE (extraction_id, ordinal)
);

CREATE INDEX material_extraction_block_unit ON public.material_extraction_block (extraction_id, unit_type);
CREATE INDEX material_extraction_block_ref ON public.material_extraction_block (extraction_id, file_id, unit_ref);

CREATE TABLE public.material_extraction_image (
    id uuid PRIMARY KEY,
    extraction_id uuid NOT NULL REFERENCES public.material_extraction (id),
    attempt integer NOT NULL,
    file_id uuid NOT NULL,
    source_object_id uuid NOT NULL,
    derived_object_id uuid,
    unit_ref varchar(200) NOT NULL,
    image_ordinal integer NOT NULL,
    kind varchar(24) NOT NULL,
    media_type varchar(100) NOT NULL,
    checksum varchar(128),
    CONSTRAINT material_extraction_image_ordinal_positive CHECK (image_ordinal > 0),
    CONSTRAINT material_extraction_image_identity UNIQUE (
        extraction_id, attempt, file_id, unit_ref, image_ordinal)
);

CREATE TABLE public.material_extraction_block_image (
    block_id bigint NOT NULL REFERENCES public.material_extraction_block (id),
    image_id uuid NOT NULL REFERENCES public.material_extraction_image (id),
    file_id uuid NOT NULL,
    attempt integer NOT NULL,
    relation_type varchar(24) NOT NULL,
    ordinal integer NOT NULL,
    CONSTRAINT material_extraction_block_image_relation_known CHECK (relation_type IN (
        'EXPLICIT', 'CAPTION', 'NEARBY_TEXT', 'LOCATION', 'DIRECTORY', 'ADJACENT_PAGE')),
    CONSTRAINT material_extraction_block_image_identity UNIQUE (block_id, image_id)
);
