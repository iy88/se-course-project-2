CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE public.search_embedding_generation (
    generation text PRIMARY KEY CHECK (btrim(generation) <> ''),
    model_id text NOT NULL CHECK (btrim(model_id) <> ''),
    vector_dimensions integer NOT NULL CHECK (vector_dimensions > 0),
    index_name text NOT NULL UNIQUE CHECK (index_name ~ '^[a-z0-9][a-z0-9_-]{0,199}$'),
    generation_status text NOT NULL CHECK (generation_status IN ('PREPARED', 'ACTIVE')),
    activated_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX search_embedding_generation_single_active
    ON public.search_embedding_generation (generation_status)
    WHERE generation_status = 'ACTIVE';

CREATE TABLE public.search_vector_snapshot (
    kind text NOT NULL CHECK (kind IN ('COURSE', 'MATERIAL')),
    subject_id uuid NOT NULL,
    candidate_id uuid NOT NULL,
    publication_epoch bigint NOT NULL CHECK (publication_epoch >= 0),
    model_generation text NOT NULL CHECK (btrim(model_generation) <> ''),
    chunk_key text NOT NULL CHECK (btrim(chunk_key) <> ''),
    input_digest text NOT NULL CHECK (btrim(input_digest) <> ''),
    model_id text NOT NULL CHECK (btrim(model_id) <> ''),
    vector_dimensions integer NOT NULL CHECK (vector_dimensions > 0),
    embedding vector NOT NULL,
    title text NOT NULL,
    text_content text NOT NULL,
    locator jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (kind, subject_id, candidate_id, publication_epoch, model_generation, chunk_key),
    CHECK (vector_dims(embedding) = vector_dimensions)
);
