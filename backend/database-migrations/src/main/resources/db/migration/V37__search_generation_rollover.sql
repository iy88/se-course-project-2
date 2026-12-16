ALTER TABLE public.search_embedding_generation
    ADD COLUMN cleanup_after timestamptz,
    ADD COLUMN deployment_target boolean NOT NULL DEFAULT false;

CREATE UNIQUE INDEX search_embedding_generation_one_target
    ON public.search_embedding_generation (deployment_target) WHERE deployment_target;

-- Keep the complete immutable document even when a publication port stops serving an old attempt.
ALTER TABLE public.search_vector_snapshot ADD COLUMN projection_document jsonb;

-- Preserve the original execution facts while exposing the last verified projection to publishers.
ALTER TABLE public.search_index_attempt
    ADD COLUMN projection_generation text,
    ADD COLUMN projection_dimensions integer,
    ADD CONSTRAINT search_attempt_projection_pair CHECK (
        (projection_generation IS NULL AND projection_dimensions IS NULL)
        OR (status = 'VERIFIED' AND projection_generation IS NOT NULL
            AND projection_dimensions IS NOT NULL AND projection_dimensions > 0));
