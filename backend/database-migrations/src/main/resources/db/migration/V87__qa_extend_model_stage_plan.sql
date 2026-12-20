-- PLAN reuses the existing model.generate route with the independent QA_PLAN purpose.
ALTER TABLE public.qa_generation_model_stage
    DROP CONSTRAINT IF EXISTS qa_generation_model_stage_stage_check;
ALTER TABLE public.qa_generation_model_stage
    ADD CONSTRAINT qa_generation_model_stage_stage_check
    CHECK (stage IN ('PLAN', 'QUERY_EMBEDDING', 'RERANK', 'GENERATE'));

ALTER TABLE public.qa_generation_model_stage
    DROP CONSTRAINT IF EXISTS qa_generation_model_stage_route_matches_stage;
ALTER TABLE public.qa_generation_model_stage
    ADD CONSTRAINT qa_generation_model_stage_route_matches_stage CHECK (
        (stage = 'PLAN' AND route = 'model.generate')
        OR (stage = 'QUERY_EMBEDDING' AND route = 'model.query-embedding')
        OR (stage = 'RERANK' AND route = 'model.rerank')
        OR (stage = 'GENERATE' AND route = 'model.generate'));
