-- Null denotes an answer written before course retrieval or before the first sources batch.
ALTER TABLE public.qa_answer_version
    ADD COLUMN course_evidence jsonb,
    ADD CONSTRAINT qa_answer_course_evidence_array
        CHECK (course_evidence IS NULL OR jsonb_typeof(course_evidence) = 'array');
