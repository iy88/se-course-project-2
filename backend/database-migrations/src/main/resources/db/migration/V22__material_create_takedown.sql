-- Takedown requests: one open request per material, impact snapshot confirmed by fingerprint.

CREATE TABLE public.material_takedown_request (
    id uuid PRIMARY KEY,
    material_id uuid NOT NULL REFERENCES public.material (id),
    target_version_id uuid NOT NULL REFERENCES public.material_version (id),
    requested_by uuid NOT NULL,
    takedown_status varchar(12) NOT NULL,
    reason text NOT NULL,
    impact_fingerprint varchar(64),
    impact_snapshot jsonb,
    impact_confirmed_version_id uuid REFERENCES public.material_version (id),
    impact_confirmed_at timestamptz,
    reviewer_id uuid,
    reviewer_role varchar(16),
    decided_at timestamptz,
    decision_reason text,
    decided_version_id uuid REFERENCES public.material_version (id),
    auto_withdrawn_version_id uuid REFERENCES public.material_version (id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT material_takedown_status_known CHECK (takedown_status IN (
        'OPEN', 'APPROVED', 'REJECTED', 'WITHDRAWN'))
);

CREATE UNIQUE INDEX material_takedown_single_open ON public.material_takedown_request (material_id)
    WHERE takedown_status = 'OPEN';

CREATE INDEX material_takedown_material ON public.material_takedown_request (material_id, created_at DESC);
