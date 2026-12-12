CREATE TABLE public.model_attempt (
    call_id uuid PRIMARY KEY,
    provider text NOT NULL CHECK (btrim(provider) <> ''),
    model text NOT NULL CHECK (btrim(model) <> ''),
    operation text NOT NULL CHECK (operation IN ('EMBEDDING', 'GENERATION', 'RERANK')),
    purpose text NOT NULL CHECK (purpose IN ('SEARCH_QUERY', 'COURSE_INDEX', 'MATERIAL_INDEX')),
    started_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('PREPARED', 'SUCCEEDED', 'FAILED', 'UNKNOWN')),
    latency_ms bigint CHECK (latency_ms >= 0),
    input_count integer CHECK (input_count >= 0),
    dimensions integer CHECK (dimensions > 0),
    tokens_in bigint CHECK (tokens_in >= 0),
    tokens_out bigint CHECK (tokens_out >= 0),
    total_tokens bigint CHECK (total_tokens >= 0),
    provider_request_id text,
    error_code text,
    retry_of_call_id uuid,
    CHECK (operation <> 'EMBEDDING' OR tokens_out IS NULL),
    CHECK (operation <> 'EMBEDDING' OR retry_of_call_id IS NULL OR retry_of_call_id <> call_id)
);

CREATE INDEX model_attempt_started
    ON public.model_attempt (started_at DESC, call_id DESC);

CREATE INDEX model_attempt_model_started
    ON public.model_attempt (provider, model, started_at DESC, call_id DESC);
