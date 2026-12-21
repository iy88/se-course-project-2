CREATE TABLE public.material_extraction_image (
    id UUID PRIMARY KEY,
    extraction_id UUID NOT NULL REFERENCES public.material_extraction (id) ON DELETE CASCADE,
    attempt INTEGER NOT NULL,
    file_id UUID NOT NULL,
    source_object_id UUID NOT NULL REFERENCES public.material_object (id),
    derived_object_id UUID NOT NULL REFERENCES public.material_object (id),
    unit_type VARCHAR(16) NOT NULL,
    unit_ref TEXT NOT NULL,
    image_ordinal INTEGER NOT NULL CHECK (image_ordinal >= 1),
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('ORIGINAL', 'DERIVED')),
    media_type VARCHAR(255) NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    CONSTRAINT uq_material_extraction_image UNIQUE (
        extraction_id, file_id, unit_type, unit_ref, image_ordinal)
);

CREATE INDEX ix_material_extraction_image_extraction
    ON public.material_extraction_image (extraction_id);
CREATE INDEX ix_material_extraction_image_derived
    ON public.material_extraction_image (derived_object_id);

CREATE TABLE public.material_extraction_block_image (
    id UUID PRIMARY KEY,
    extraction_id UUID NOT NULL REFERENCES public.material_extraction (id) ON DELETE CASCADE,
    block_id BIGINT NOT NULL REFERENCES public.material_extraction_block (id) ON DELETE CASCADE,
    image_id UUID NOT NULL REFERENCES public.material_extraction_image (id) ON DELETE CASCADE,
    file_id UUID NOT NULL,
    attempt INTEGER NOT NULL,
    relation_type VARCHAR(24) NOT NULL,
    ordinal INTEGER NOT NULL CHECK (ordinal >= 1),
    CONSTRAINT uq_material_extraction_block_image UNIQUE (block_id, image_id, relation_type)
);

CREATE INDEX ix_material_extraction_block_image_extraction
    ON public.material_extraction_block_image (extraction_id);
