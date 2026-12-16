-- One index batch is identified by its candidate, model and content. A batch that is sent again can then be
-- recorded as the retry of the call that failed or ended with an unknown result.
ALTER TABLE public.model_attempt ADD COLUMN request_key text;

CREATE INDEX model_attempt_request_key
    ON public.model_attempt (request_key, started_at DESC, call_id DESC)
    WHERE request_key IS NOT NULL;
