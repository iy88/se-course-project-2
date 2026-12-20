-- QA citation ordering and answer-basis material identity.
-- Nullable columns and backfill keep historical rows readable; new rows are always populated.

ALTER TABLE public.qa_citation
    ADD COLUMN IF NOT EXISTS ordinal integer CHECK (ordinal IS NULL OR ordinal >= 0);

ALTER TABLE public.qa_part_citation
    ADD COLUMN IF NOT EXISTS ordinal integer CHECK (ordinal IS NULL OR ordinal >= 0);

ALTER TABLE public.qa_answer_basis
    ADD COLUMN IF NOT EXISTS material_id uuid;

WITH ranked AS (
    SELECT citation_id,
           row_number() OVER (PARTITION BY answer_version_id
                              ORDER BY ordinal NULLS LAST, citation_id) - 1 AS next_ordinal
    FROM public.qa_citation
)
UPDATE public.qa_citation c
SET ordinal = ranked.next_ordinal
FROM ranked
WHERE c.citation_id = ranked.citation_id AND c.ordinal IS NULL;

WITH ranked AS (
    SELECT part_id, citation_id,
           row_number() OVER (PARTITION BY part_id
                              ORDER BY ordinal NULLS LAST, citation_id) - 1 AS next_ordinal
    FROM public.qa_part_citation
)
UPDATE public.qa_part_citation pc
SET ordinal = ranked.next_ordinal
FROM ranked
WHERE pc.part_id = ranked.part_id AND pc.citation_id = ranked.citation_id
  AND pc.ordinal IS NULL;

UPDATE public.qa_answer_basis b
SET material_id = c.material_id
FROM (
    SELECT DISTINCT ON (answer_version_id, material_version_id)
           answer_version_id, material_version_id, material_id
    FROM public.qa_citation
    ORDER BY answer_version_id, material_version_id, citation_id
) c
WHERE b.answer_version_id = c.answer_version_id
  AND b.material_version_id = c.material_version_id
  AND b.material_id IS NULL;

CREATE INDEX IF NOT EXISTS qa_citation_answer_ordinal
    ON public.qa_citation (answer_version_id, ordinal);
