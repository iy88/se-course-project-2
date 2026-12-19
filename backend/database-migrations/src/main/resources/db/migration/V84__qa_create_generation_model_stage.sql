-- Persisted QA model-stage tasks and their immutable result references/fingerprints.
-- Only query vectors and rerank scores are kept as structured results; answer text never lives here.
CREATE TABLE public.qa_generation_model_stage (
    task_id uuid PRIMARY KEY,
    item_id uuid NOT NULL,
    generation_id uuid NOT NULL REFERENCES public.qa_generation (id),
    stage_revision bigint NOT NULL CHECK (stage_revision >= 0),
    stage text NOT NULL CHECK (stage IN ('QUERY_EMBEDDING', 'RERANK', 'GENERATE')),
    route text NOT NULL CHECK (route IN ('model.query-embedding', 'model.rerank', 'model.generate')),
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no > 0),
    execution_epoch integer NOT NULL CHECK (execution_epoch >= 0),
    task_state text NOT NULL CHECK (task_state IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    fingerprint text CHECK (fingerprint IS NULL OR btrim(fingerprint) <> ''),
    result_ref text CHECK (result_ref IS NULL OR btrim(result_ref) <> ''),
    result_payload jsonb CHECK (result_payload IS NULL OR jsonb_typeof(result_payload) = 'object'),
    failure_code text CHECK (failure_code IS NULL OR btrim(failure_code) <> ''),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    completion_applied_at timestamptz,
    CONSTRAINT qa_generation_model_stage_revision_key UNIQUE (generation_id, stage_revision),
    CONSTRAINT qa_generation_model_stage_task_revision_key UNIQUE (task_id, stage_revision),
    CONSTRAINT qa_generation_model_stage_route_matches_stage CHECK (
        (stage = 'QUERY_EMBEDDING' AND route = 'model.query-embedding')
        OR (stage = 'RERANK' AND route = 'model.rerank')
        OR (stage = 'GENERATE' AND route = 'model.generate')),
    CONSTRAINT qa_generation_model_stage_terminal_result CHECK (
        (task_state IN ('SUCCEEDED', 'FAILED')) = (result_ref IS NOT NULL)),
    CONSTRAINT qa_generation_model_stage_failure_code CHECK (
        (task_state = 'FAILED') = (failure_code IS NOT NULL))
);

CREATE INDEX qa_generation_model_stage_generation
    ON public.qa_generation_model_stage (generation_id, stage, stage_revision DESC);

CREATE INDEX qa_generation_model_stage_pending
    ON public.qa_generation_model_stage (task_state, updated_at)
    WHERE task_state IN ('QUEUED', 'RUNNING');
