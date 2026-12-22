CREATE TABLE public.qa_attachment_extraction (
    id UUID PRIMARY KEY,
    attachment_id UUID NOT NULL REFERENCES public.qa_attachment (id),
    original_checksum VARCHAR(128) NOT NULL,
    extractor_version VARCHAR(64) NOT NULL,
    extraction_status VARCHAR(20) NOT NULL
        CHECK (extraction_status IN ('NOT_EXTRACTED', 'EXTRACTING', 'READY', 'FAILED')),
    attempt INT NOT NULL CHECK (attempt >= 1),
    execution_epoch UUID,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    failure_code VARCHAR(64),
    retryable BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_qa_attachment_extraction_key
        UNIQUE (attachment_id, original_checksum, extractor_version)
);

CREATE INDEX ix_qa_attachment_extraction_attachment
    ON public.qa_attachment_extraction (attachment_id);

CREATE TABLE public.qa_attachment_text_segment (
    id UUID PRIMARY KEY,
    extraction_id UUID NOT NULL REFERENCES public.qa_attachment_extraction (id) ON DELETE CASCADE,
    ordinal INT NOT NULL CHECK (ordinal >= 0),
    unit_type VARCHAR(16) NOT NULL,
    unit_ref VARCHAR(200) NOT NULL,
    text TEXT NOT NULL,
    CONSTRAINT uq_qa_attachment_text_segment_ordinal UNIQUE (extraction_id, ordinal)
);

CREATE TABLE public.qa_attachment_image (
    id UUID PRIMARY KEY,
    extraction_id UUID NOT NULL REFERENCES public.qa_attachment_extraction (id) ON DELETE CASCADE,
    ordinal INT NOT NULL CHECK (ordinal >= 0),
    unit_type VARCHAR(16),
    unit_ref VARCHAR(200),
    image_ordinal INT NOT NULL CHECK (image_ordinal >= 0),
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('ORIGINAL', 'DERIVED')),
    media_type VARCHAR(255) NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    object_id UUID NOT NULL REFERENCES public.qa_attachment_object (id),
    CONSTRAINT uq_qa_attachment_image_ordinal UNIQUE (extraction_id, ordinal)
);

CREATE INDEX ix_qa_attachment_image_extraction
    ON public.qa_attachment_image (extraction_id);
