-- Model tasks, attempts, completion receipts and execution/usage facts.
-- Existing I02 embedding rows remain readable through the retained model_attempt columns.

-- One startup authorization per configured role, consumed once for the entire database.
CREATE TABLE public.model_admission_bootstrap (
    admission_kind text PRIMARY KEY CHECK (admission_kind IN ('EMBEDDING', 'GENERATION', 'RERANK')),
    initialized_at timestamptz
);

INSERT INTO public.model_admission_bootstrap (admission_kind)
VALUES ('EMBEDDING'), ('GENERATION'), ('RERANK');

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

CREATE TABLE public.model_attempt (
    call_id uuid PRIMARY KEY,
    provider text NOT NULL CHECK (btrim(provider) <> ''),
    model text NOT NULL CHECK (btrim(model) <> ''),
    operation text NOT NULL CHECK (operation IN ('EMBEDDING', 'GENERATION', 'RERANK')),
    purpose text NOT NULL CONSTRAINT model_attempt_purpose_check CHECK (purpose IN (
        'SEARCH_QUERY', 'COURSE_INDEX', 'MATERIAL_INDEX',
        'QA_PLAN', 'QA_QUERY', 'QA_RERANK', 'QA_GENERATION', 'QA_TITLE')),
    started_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('PREPARED', 'SUCCEEDED', 'FAILED', 'UNKNOWN')),
    latency_ms bigint CHECK (latency_ms >= 0),
    input_count integer CHECK (input_count >= 0),
    dimensions integer CHECK (dimensions > 0),
    tokens_in bigint CHECK (tokens_in >= 0),
    tokens_out bigint CHECK (tokens_out >= 0),
    total_tokens bigint CHECK (total_tokens >= 0),
    reasoning_tokens bigint,
    provider_request_id text,
    error_code text,
    retry_of_call_id uuid,
    request_key text,
    account_id uuid,
    budget_mode text CHECK (budget_mode IS NULL OR budget_mode IN
        ('STUDENT_OR_TEACHER', 'ADMIN_EXEMPT', 'SYSTEM_EXEMPT')),
    pricing_version text,
    estimated_cost numeric(38, 12) CHECK (estimated_cost IS NULL OR estimated_cost >= 0),
    actual_cost numeric(38, 12) CHECK (actual_cost IS NULL OR actual_cost >= 0),
    budget_reservation_id uuid,
    authorized_at timestamptz,
    send_before timestamptz,
    task_id uuid,
    item_id uuid,
    answer_version_id uuid,
    sent_at timestamptz,
    ended_at timestamptz,
    cache_hit_input_tokens bigint,
    execution_epoch bigint,
    outbound_state text NOT NULL DEFAULT 'PREPARED',
    provider_permit_ref text,
    provider_permit_expires_at timestamptz,
    lease_expires_at timestamptz,
    input_credit_rate numeric(18, 6),
    output_credit_rate numeric(18, 6),
    cache_hit_credit_rate numeric(18, 6),
    CHECK (operation <> 'EMBEDDING' OR tokens_out IS NULL),
    CHECK (operation <> 'EMBEDDING' OR retry_of_call_id IS NULL OR retry_of_call_id <> call_id),
    CONSTRAINT model_attempt_reasoning_tokens_check CHECK (
        reasoning_tokens IS NULL OR (
            operation = 'GENERATION' AND reasoning_tokens >= 0
            AND (tokens_out IS NULL OR reasoning_tokens <= tokens_out)
            AND (total_tokens IS NULL OR reasoning_tokens <= total_tokens)
        )
    ),
    CONSTRAINT model_attempt_cache_hit_check CHECK (
        cache_hit_input_tokens IS NULL
        OR (tokens_in IS NOT NULL AND cache_hit_input_tokens <= tokens_in)),
    CONSTRAINT model_attempt_execution_epoch_check CHECK (
        execution_epoch IS NULL OR execution_epoch >= 0),
    CONSTRAINT model_attempt_outbound_state_check CHECK (
        outbound_state IN ('PREPARED', 'AUTHORIZED', 'SENT')),
    CONSTRAINT model_attempt_rates_check CHECK (
        (input_credit_rate IS NULL OR input_credit_rate >= 0)
        AND (output_credit_rate IS NULL OR output_credit_rate >= 0)
        AND (cache_hit_credit_rate IS NULL OR cache_hit_credit_rate >= 0)),
    CONSTRAINT model_attempt_task_fk FOREIGN KEY (task_id)
        REFERENCES public.model_task (id) ON DELETE RESTRICT,
    CONSTRAINT model_attempt_task_item_fk FOREIGN KEY (task_id, item_id)
        REFERENCES public.model_task_item (task_id, id) ON DELETE RESTRICT,
    CONSTRAINT model_attempt_retry_fk FOREIGN KEY (retry_of_call_id)
        REFERENCES public.model_attempt (call_id) ON DELETE RESTRICT,
    CONSTRAINT model_attempt_task_item_pair CHECK (item_id IS NULL OR task_id IS NOT NULL)
);

CREATE INDEX model_attempt_recovery
    ON public.model_attempt (send_before, call_id)
    WHERE operation = 'EMBEDDING' AND budget_reservation_id IS NOT NULL
      AND outcome = 'PREPARED' AND error_code IS NULL;

CREATE INDEX model_attempt_started
    ON public.model_attempt (started_at DESC, call_id DESC);

CREATE INDEX model_attempt_model_started
    ON public.model_attempt (model, started_at DESC, call_id DESC);

CREATE INDEX model_attempt_request_key
    ON public.model_attempt (request_key, started_at DESC, call_id DESC)
    WHERE request_key IS NOT NULL;

CREATE INDEX model_attempt_account_started
    ON public.model_attempt (account_id, started_at DESC, call_id DESC)
    WHERE account_id IS NOT NULL;

CREATE INDEX model_attempt_task
    ON public.model_attempt (task_id, item_id, started_at DESC, call_id DESC)
    WHERE task_id IS NOT NULL;

CREATE INDEX model_attempt_authorized_unsent
    ON public.model_attempt (send_before, call_id)
    WHERE outbound_state = 'AUTHORIZED' AND outcome = 'PREPARED' AND sent_at IS NULL;

-- Immutable QA completion credential written in the same transaction as the successful model result.
CREATE TABLE public.model_completion_receipt (
    task_id uuid PRIMARY KEY,
    generation_id uuid NOT NULL,
    attempt_id uuid NOT NULL,
    producer_execution_epoch bigint NOT NULL CHECK (producer_execution_epoch >= 1),
    final_batch_no bigint NOT NULL CHECK (final_batch_no >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT model_completion_receipt_generation_attempt_key UNIQUE (generation_id, attempt_id),
    CONSTRAINT model_completion_receipt_task_fk FOREIGN KEY (task_id)
        REFERENCES public.model_task (id) ON DELETE RESTRICT
);

CREATE INDEX model_completion_receipt_generation
    ON public.model_completion_receipt (generation_id, created_at DESC, task_id DESC);

CREATE FUNCTION public.model_completion_receipt_immutable() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'model completion receipt is immutable';
END;
$$;

CREATE TRIGGER model_completion_receipt_immutable
    BEFORE UPDATE OR DELETE ON public.model_completion_receipt
    FOR EACH ROW EXECUTE FUNCTION public.model_completion_receipt_immutable();
