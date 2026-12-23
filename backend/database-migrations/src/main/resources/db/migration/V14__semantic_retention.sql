-- Start the retention clock only once a reference is retired. Existing closed
-- intervals receive the same grace period as newly closed intervals.
ALTER TABLE public.semantic_corpus ADD COLUMN inactive_since timestamptz;
ALTER TABLE public.semantic_vector_projection ADD COLUMN retired_at timestamptz;
UPDATE public.semantic_vector_projection SET retired_at = now() WHERE valid_until IS NOT NULL;
ALTER TABLE public.semantic_compute_batch ADD COLUMN retired_at timestamptz;

CREATE INDEX semantic_uncovered_failures ON public.semantic_compute_batch
    (recovery_epoch, task_type, scope_key, captured_to_revision) WHERE compute_batch_status = 'FAILED';
CREATE INDEX semantic_batch_retired ON public.semantic_compute_batch (retired_at, batch_id)
    WHERE compute_batch_status IN ('SUCCEEDED', 'DISCARDED', 'FAILED');
CREATE INDEX semantic_receipt_batch ON public.semantic_recommend_dispatch_receipt (batch_id);
CREATE INDEX semantic_retired_mapping ON public.semantic_vector_projection (retired_at)
    WHERE valid_until IS NOT NULL;
CREATE INDEX semantic_mapping_digest ON public.semantic_vector_projection (vector_digest);
CREATE INDEX semantic_item_digest ON public.semantic_recommendation_item (vector_digest);
CREATE INDEX semantic_mapped_course ON public.semantic_vector_projection (model_generation, course_id)
    WHERE valid_until IS NULL AND section_id IS NULL;

-- Retry only the opaque cache namespace if Redis was unavailable during deletion.
CREATE TABLE public.semantic_cache_eviction (
    namespace_digest text PRIMARY KEY,
    requested_at timestamptz NOT NULL DEFAULT now()
);
