-- Freeze the submitted candidate on the review request so reviewers read the submitted
-- transcript even while the draft keeps changing. Approved legacy requests continue to fall
-- back to publication_content_id.

ALTER TABLE public.course_review_request
    ADD COLUMN candidate_content_id uuid REFERENCES public.course_content(id);
