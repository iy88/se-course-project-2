-- Freeze the previous published snapshot on review requests at submission time.
-- First-publication requests have no previous snapshot; later updates must not drift
-- when newer snapshots are written. Existing rows are backfilled from the latest
-- published snapshot taken no later than the request submission.

ALTER TABLE public.course_review_request
    ADD COLUMN previous_snapshot_id uuid,
    ADD CONSTRAINT course_review_previous_snapshot_fk
        FOREIGN KEY (previous_snapshot_id) REFERENCES public.course_snapshot(id) ON DELETE SET NULL,
    ADD CONSTRAINT course_review_first_publish_no_previous_snapshot
        CHECK (type <> 'FIRST_PUBLISH' OR previous_snapshot_id IS NULL);

UPDATE public.course_review_request request
SET previous_snapshot_id = (
    SELECT snapshot.id
    FROM public.course_snapshot snapshot
    WHERE snapshot.course_id = request.course_id
      AND snapshot.published_flag
      AND snapshot.review_request_id IS DISTINCT FROM request.id
      AND snapshot.taken_at <= request.submitted_at
    ORDER BY snapshot.taken_at DESC, snapshot.id DESC
    LIMIT 1
)
WHERE request.type <> 'FIRST_PUBLISH';

CREATE INDEX course_review_previous_snapshot
    ON public.course_review_request (previous_snapshot_id)
    WHERE previous_snapshot_id IS NOT NULL;
