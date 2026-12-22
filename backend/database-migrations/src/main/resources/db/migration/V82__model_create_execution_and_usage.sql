-- I03 model execution, one-time outbound authorization and QA usage facts.
-- Existing I02 embedding rows remain readable through their retained V32 columns.

CREATE TABLE public.model_task (
    id uuid PRIMARY KEY,
    caller text NOT NULL CHECK (btrim(caller) <> ''),
    request_id uuid NOT NULL,
    business_ref text NOT NULL CHECK (btrim(business_ref) <> ''),
    operation text NOT NULL CHECK (operation IN ('EMBEDDING', 'GENERATION', 'RERANK')),
    stage text NOT NULL DEFAULT 'DEFAULT' CHECK (btrim(stage) <> ''),
    provider text NOT NULL CHECK (btrim(provider) <> ''),
    model text NOT NULL CHECK (btrim(model) <> ''),
    state text NOT NULL DEFAULT 'QUEUED'
        CHECK (state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT', 'SUCCEEDED', 'PARTIAL_FAILED', 'FAILED')),
    deadline timestamptz NOT NULL,
    dispatch_no bigint NOT NULL DEFAULT 0 CHECK (dispatch_no >= 0),
    execution_epoch bigint NOT NULL DEFAULT 0 CHECK (execution_epoch >= 0),
    execution_deadline timestamptz,
    result_ref text,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    ended_at timestamptz,
    payload_hash text NOT NULL CHECK (btrim(payload_hash) <> ''),
    CONSTRAINT model_task_caller_request_key UNIQUE (caller, request_id),
    CONSTRAINT model_task_terminal_ended_check CHECK (
        (state IN ('SUCCEEDED', 'PARTIAL_FAILED', 'FAILED')) = (ended_at IS NOT NULL))
);

CREATE INDEX model_task_due
    ON public.model_task (state, deadline, id)
    WHERE state IN ('QUEUED', 'RETRY_WAIT');

CREATE INDEX model_task_business
    ON public.model_task (business_ref, created_at DESC, id DESC);

CREATE TABLE public.model_task_item (
    id uuid PRIMARY KEY,
    task_id uuid NOT NULL REFERENCES public.model_task (id),
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    input_ref text NOT NULL CHECK (btrim(input_ref) <> ''),
    state text NOT NULL DEFAULT 'QUEUED'
        CHECK (state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT', 'SUCCEEDED', 'FAILED')),
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    result_ref text,
    failure_code text CHECK (failure_code IS NULL OR btrim(failure_code) <> ''),
    CONSTRAINT model_task_item_task_ordinal_key UNIQUE (task_id, ordinal),
    CONSTRAINT model_task_item_task_id_key UNIQUE (task_id, id)
);

CREATE INDEX model_task_item_task
    ON public.model_task_item (task_id, ordinal);

ALTER TABLE public.model_attempt
    ADD COLUMN task_id uuid,
    ADD COLUMN item_id uuid,
    ADD COLUMN answer_version_id uuid,
    ADD COLUMN sent_at timestamptz,
    ADD COLUMN ended_at timestamptz,
    ADD COLUMN cache_hit_input_tokens bigint,
    ADD COLUMN execution_epoch bigint,
    ADD COLUMN outbound_state text NOT NULL DEFAULT 'PREPARED',
    ADD COLUMN provider_permit_ref text,
    ADD COLUMN provider_permit_expires_at timestamptz,
    ADD COLUMN input_credit_rate numeric(18, 6),
    ADD COLUMN output_credit_rate numeric(18, 6),
    ADD COLUMN cache_hit_credit_rate numeric(18, 6);

ALTER TABLE public.model_attempt
    DROP CONSTRAINT IF EXISTS model_attempt_purpose_check;
ALTER TABLE public.model_attempt
    ADD CONSTRAINT model_attempt_purpose_check CHECK (purpose IN (
        'SEARCH_QUERY', 'COURSE_INDEX', 'MATERIAL_INDEX',
        'QA_PLAN', 'QA_QUERY', 'QA_RERANK', 'QA_GENERATION'));
ALTER TABLE public.model_attempt
    ADD CONSTRAINT model_attempt_cache_hit_check CHECK (
        cache_hit_input_tokens IS NULL
        OR (tokens_in IS NOT NULL AND cache_hit_input_tokens <= tokens_in));
ALTER TABLE public.model_attempt
    ADD CONSTRAINT model_attempt_execution_epoch_check CHECK (
        execution_epoch IS NULL OR execution_epoch >= 0);
ALTER TABLE public.model_attempt
    ADD CONSTRAINT model_attempt_outbound_state_check CHECK (
        outbound_state IN ('PREPARED', 'AUTHORIZED', 'SENT'));
ALTER TABLE public.model_attempt
    ADD CONSTRAINT model_attempt_rates_check CHECK (
        (input_credit_rate IS NULL OR input_credit_rate >= 0)
        AND (output_credit_rate IS NULL OR output_credit_rate >= 0)
        AND (cache_hit_credit_rate IS NULL OR cache_hit_credit_rate >= 0));

-- Existing embedding attempts were sent unless their reservation expired unconfirmed.
UPDATE public.model_attempt
SET outbound_state = CASE
        WHEN outcome = 'PREPARED' THEN 'PREPARED'
        WHEN error_code = 'EMBEDDING_RECOVERY_UNKNOWN' THEN 'AUTHORIZED'
        ELSE 'SENT'
    END,
    sent_at = CASE
        WHEN outcome <> 'PREPARED' AND error_code IS DISTINCT FROM 'EMBEDDING_RECOVERY_UNKNOWN'
            THEN started_at
        ELSE NULL
    END,
    ended_at = CASE WHEN outcome <> 'PREPARED' THEN started_at ELSE NULL END;

CREATE INDEX model_attempt_task
    ON public.model_attempt (task_id, item_id, started_at DESC, call_id DESC)
    WHERE task_id IS NOT NULL;

CREATE INDEX model_attempt_authorized_unsent
    ON public.model_attempt (send_before, call_id)
    WHERE outbound_state = 'AUTHORIZED' AND outcome = 'PREPARED' AND sent_at IS NULL;
