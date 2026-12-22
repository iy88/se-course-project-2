-- QA stream-owned persistence: answer parts/citations used by stream snapshots, committed
-- batch credentials, and append-only session stream events with bounded prefix pruning.

CREATE TABLE public.qa_answer_part (
    id uuid PRIMARY KEY,
    answer_version_id uuid NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    kind text NOT NULL CHECK (kind IN ('REASONING_SUMMARY', 'MATERIAL', 'GENERAL', 'NOTICE')),
    markdown text NOT NULL DEFAULT '',
    CONSTRAINT qa_answer_part_answer_ordinal UNIQUE (answer_version_id, ordinal),
    CONSTRAINT qa_answer_part_answer_id UNIQUE (answer_version_id, id)
);

CREATE INDEX qa_answer_part_answer_order
    ON public.qa_answer_part (answer_version_id, ordinal);

CREATE TABLE public.qa_citation (
    citation_id uuid PRIMARY KEY,
    answer_version_id uuid NOT NULL,
    material_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    material_file_id uuid NOT NULL,
    title_snapshot text NOT NULL,
    file_name_snapshot text NOT NULL,
    course_title_snapshot text,
    locator_snapshot jsonb NOT NULL CHECK (jsonb_typeof(locator_snapshot) IN ('array', 'object')),
    CONSTRAINT qa_citation_answer_id UNIQUE (answer_version_id, citation_id)
);

CREATE INDEX qa_citation_answer
    ON public.qa_citation (answer_version_id, citation_id);

CREATE TABLE public.qa_part_citation (
    part_id uuid NOT NULL REFERENCES public.qa_answer_part (id),
    citation_id uuid NOT NULL REFERENCES public.qa_citation (citation_id),
    PRIMARY KEY (part_id, citation_id)
);

CREATE FUNCTION public.qa_part_citation_same_answer() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM public.qa_answer_part p
        JOIN public.qa_citation c ON c.citation_id = NEW.citation_id
        WHERE p.id = NEW.part_id AND p.answer_version_id = c.answer_version_id
    ) THEN
        RAISE EXCEPTION 'part and citation must belong to the same answer version';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER qa_part_citation_same_answer
    BEFORE INSERT OR UPDATE ON public.qa_part_citation
    FOR EACH ROW EXECUTE FUNCTION public.qa_part_citation_same_answer();

CREATE TABLE public.qa_answer_basis (
    answer_version_id uuid NOT NULL,
    material_version_id uuid NOT NULL,
    PRIMARY KEY (answer_version_id, material_version_id)
);

CREATE TABLE public.qa_stream_event (
    session_id uuid NOT NULL,
    seq bigint NOT NULL CHECK (seq > 0),
    event_type text NOT NULL CHECK (event_type IN ('path_changed', 'sources', 'delta',
        'completed', 'failed', 'query_usage_updated', 'session_deleted')),
    answer_version_id uuid,
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (session_id, seq)
);

CREATE INDEX qa_stream_event_cleanup
    ON public.qa_stream_event (created_at, session_id, seq);

CREATE TABLE public.qa_stream_batch (
    generation_id uuid NOT NULL,
    attempt_id uuid NOT NULL,
    producer_execution_epoch bigint NOT NULL CHECK (producer_execution_epoch >= 1),
    batch_no bigint NOT NULL CHECK (batch_no >= 1),
    payload_hash text NOT NULL CHECK (btrim(payload_hash) <> ''),
    committed_at timestamptz NOT NULL,
    PRIMARY KEY (generation_id, attempt_id, batch_no)
);

CREATE INDEX qa_stream_batch_attempt
    ON public.qa_stream_batch (generation_id, attempt_id, batch_no);
