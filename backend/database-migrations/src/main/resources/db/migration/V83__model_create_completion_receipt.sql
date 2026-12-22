-- Immutable QA completion credential written in the same transaction as the successful model result.
CREATE TABLE public.model_completion_receipt (
    task_id uuid PRIMARY KEY,
    generation_id uuid NOT NULL,
    attempt_id uuid NOT NULL,
    producer_execution_epoch bigint NOT NULL CHECK (producer_execution_epoch >= 1),
    final_batch_no bigint NOT NULL CHECK (final_batch_no >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT model_completion_receipt_generation_attempt_key UNIQUE (generation_id, attempt_id)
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
