-- Opaque course review request identifier reserving a material candidate for joint review.
-- The course slice owns the referenced request; no cross-module foreign key is declared here.

ALTER TABLE public.material_version
    ADD COLUMN joint_review_request_id uuid;

CREATE INDEX material_version_joint_review
    ON public.material_version (joint_review_request_id)
    WHERE joint_review_request_id IS NOT NULL;
