ALTER TABLE public.search_embedding_generation
    DROP CONSTRAINT search_embedding_generation_generation_status_check,
    ADD CONSTRAINT search_embedding_generation_generation_status_check
        CHECK (generation_status IN ('PREPARED', 'ACTIVE', 'RETIRED')),
    ADD CONSTRAINT search_embedding_generation_retired_was_active_check
        CHECK (generation_status <> 'RETIRED' OR activated_at IS NOT NULL);

ALTER TABLE public.search_embedding_generation
    ADD COLUMN index_deleted_at timestamptz,
    ADD CONSTRAINT search_embedding_generation_deleted_is_retired_check
        CHECK (index_deleted_at IS NULL OR generation_status = 'RETIRED');

-- A retired index can be removed out of transaction and must never be activated again.
CREATE FUNCTION public.search_keep_generation_retired() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.generation_status = 'RETIRED'
       AND (NEW.generation_status <> 'RETIRED' OR NEW.index_name <> OLD.index_name
            OR NEW.generation <> OLD.generation) THEN
        RAISE EXCEPTION 'A retired search generation cannot be reused';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER search_keep_generation_retired
    BEFORE UPDATE ON public.search_embedding_generation
    FOR EACH ROW EXECUTE FUNCTION public.search_keep_generation_retired();
