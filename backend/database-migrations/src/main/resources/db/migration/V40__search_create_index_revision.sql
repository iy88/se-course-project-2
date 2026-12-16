-- A committed searchable index has one monotonic revision. Readers use it to invalidate rankings
-- without scanning the index tables, so every visibility change advances it in its own transaction.
CREATE TABLE public.search_index_revision (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0)
);

INSERT INTO public.search_index_revision (singleton, revision) VALUES (true, 0);

-- A batch rebuild updates many attempts in separate statements but commits one index version. The
-- transaction-local flag collapses those trigger calls into one revision increment.
CREATE FUNCTION public.search_index_revision_advance() RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
    IF pg_catalog.current_setting('project2.search_index_revision_bumped', true) IS DISTINCT FROM 'on' THEN
        UPDATE public.search_index_revision SET revision = revision + 1 WHERE singleton;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'The search index revision row is missing';
        END IF;
        PERFORM pg_catalog.set_config('project2.search_index_revision_bumped', 'on', true);
    END IF;
END;
$$;

-- New verified attempts and projections changed by a later rebuild are visible immediately.
CREATE FUNCTION public.search_index_revision_after_attempt_insert() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status = 'VERIFIED' THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

CREATE FUNCTION public.search_index_revision_after_attempt_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    -- Batch rebuilds update every verified attempt at once and must advance the revision only once.
    IF EXISTS (
        SELECT 1
        FROM new_rows new_attempt
        JOIN old_rows old_attempt
          ON old_attempt.kind = new_attempt.kind
         AND old_attempt.subject_id = new_attempt.subject_id
         AND old_attempt.candidate_id = new_attempt.candidate_id
         AND old_attempt.publication_epoch = new_attempt.publication_epoch
         AND old_attempt.attempt = new_attempt.attempt
        WHERE (new_attempt.status = 'VERIFIED'
               AND old_attempt.status IS DISTINCT FROM 'VERIFIED')
           OR (old_attempt.status = 'VERIFIED'
               AND new_attempt.status IS DISTINCT FROM 'VERIFIED')
           OR (new_attempt.status = 'VERIFIED'
               AND old_attempt.status = 'VERIFIED'
               AND (new_attempt.projection_generation IS DISTINCT FROM old_attempt.projection_generation
                    OR new_attempt.projection_dimensions IS DISTINCT FROM old_attempt.projection_dimensions
                    OR new_attempt.projection_rules IS DISTINCT FROM old_attempt.projection_rules
                    OR new_attempt.projection_digest IS DISTINCT FROM old_attempt.projection_digest
                    OR new_attempt.projection_document_count IS DISTINCT FROM old_attempt.projection_document_count))
    ) THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

-- Only a newly recorded exact retirement removes a verified scope. A repeated retirement inserts
-- no row and therefore does not advance the revision.
CREATE FUNCTION public.search_index_revision_after_retirement() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    PERFORM public.search_index_revision_advance();
    RETURN NULL;
END;
$$;

-- The active model generation is part of the searchable index identity.
CREATE FUNCTION public.search_index_revision_after_generation_insert() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.generation_status = 'ACTIVE' THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

CREATE FUNCTION public.search_index_revision_after_generation_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    -- A rollover retires the old generation and activates the new one in one transaction; the
    -- switch advances the revision once, when the new generation becomes the active one.
    IF EXISTS (
        SELECT 1
        FROM new_rows new_generation
        JOIN old_rows old_generation ON old_generation.generation = new_generation.generation
        WHERE new_generation.generation_status = 'ACTIVE'
          AND old_generation.generation_status IS DISTINCT FROM 'ACTIVE'
    ) THEN
        PERFORM public.search_index_revision_advance();
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER search_index_revision_attempt_insert
    AFTER INSERT ON public.search_index_attempt
    FOR EACH ROW EXECUTE FUNCTION public.search_index_revision_after_attempt_insert();

CREATE TRIGGER search_index_revision_attempt_update
    AFTER UPDATE ON public.search_index_attempt
    REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
    FOR EACH STATEMENT EXECUTE FUNCTION public.search_index_revision_after_attempt_update();

CREATE TRIGGER search_index_revision_retirement_insert
    AFTER INSERT ON public.search_scope_retirement
    FOR EACH ROW EXECUTE FUNCTION public.search_index_revision_after_retirement();

CREATE TRIGGER search_index_revision_generation_insert
    AFTER INSERT ON public.search_embedding_generation
    FOR EACH ROW EXECUTE FUNCTION public.search_index_revision_after_generation_insert();

CREATE TRIGGER search_index_revision_generation_update
    AFTER UPDATE ON public.search_embedding_generation
    REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
    FOR EACH STATEMENT EXECUTE FUNCTION public.search_index_revision_after_generation_update();
