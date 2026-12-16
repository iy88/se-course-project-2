-- Publication receipt outcomes become queryable material version states.
-- Failed publication stays retryable by an administrator; invalidated publication needs resubmission.

ALTER TABLE public.material_version
    DROP CONSTRAINT material_version_status_known,
    ADD CONSTRAINT material_version_status_known CHECK (version_status IN (
        'EDITING', 'PENDING_REVIEW', 'APPROVED_PENDING_PUBLICATION',
        'PUBLICATION_FAILED', 'PUBLICATION_INVALIDATED', 'AVAILABLE',
        'SUPERSEDED', 'REJECTED', 'WITHDRAWN', 'OFF_SHELF'));

DROP INDEX public.material_version_single_candidate;

CREATE UNIQUE INDEX material_version_single_candidate ON public.material_version (material_id)
    WHERE version_status IN ('PENDING_REVIEW', 'APPROVED_PENDING_PUBLICATION', 'PUBLICATION_FAILED');
