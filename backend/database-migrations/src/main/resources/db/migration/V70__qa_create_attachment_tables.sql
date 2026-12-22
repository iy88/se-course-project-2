CREATE TABLE public.qa_attachment_object (
    id UUID PRIMARY KEY,
    immutable_key VARCHAR(512) NOT NULL UNIQUE,
    media_type VARCHAR(255) NOT NULL,
    size_bytes BIGINT CHECK (size_bytes IS NULL OR size_bytes > 0),
    checksum VARCHAR(128),
    object_state VARCHAR(20) NOT NULL CHECK (object_state IN ('ISSUED', 'CONFIRMED', 'CLEANUP_PENDING', 'DELETED')),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE public.qa_attachment (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    object_id UUID NOT NULL UNIQUE REFERENCES public.qa_attachment_object (id),
    filename VARCHAR(255) NOT NULL,
    media_type VARCHAR(255) NOT NULL,
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    stored_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    object_missing_at TIMESTAMPTZ,
    CONSTRAINT uq_qa_attachment_session_id UNIQUE (session_id, id),
    CONSTRAINT ck_qa_attachment_expiry CHECK (expires_at > stored_at)
);

CREATE INDEX ix_qa_attachment_session ON public.qa_attachment (session_id);
CREATE INDEX ix_qa_attachment_expiry ON public.qa_attachment (expires_at) WHERE object_missing_at IS NULL;

CREATE TABLE public.qa_attachment_upload (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    issuer_id UUID NOT NULL,
    request_id UUID NOT NULL,
    object_id UUID NOT NULL UNIQUE REFERENCES public.qa_attachment_object (id),
    declared_size BIGINT NOT NULL CHECK (declared_size > 0),
    filename VARCHAR(255) NOT NULL,
    media_type VARCHAR(255) NOT NULL,
    checksum_algorithm VARCHAR(32) NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    spec_hash VARCHAR(64) NOT NULL,
    latest_signature_expiry TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    confirmed_attachment_id UUID REFERENCES public.qa_attachment (id),
    CONSTRAINT uq_qa_attachment_upload_request UNIQUE (issuer_id, session_id, request_id),
    CONSTRAINT ck_qa_attachment_upload_signature_expiry CHECK (latest_signature_expiry > created_at)
);

CREATE INDEX ix_qa_attachment_upload_expiry
    ON public.qa_attachment_upload (latest_signature_expiry)
    WHERE confirmed_attachment_id IS NULL;
