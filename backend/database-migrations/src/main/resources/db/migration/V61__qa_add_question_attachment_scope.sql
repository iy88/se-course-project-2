-- Attachment rows are owned by the material slice; QA stores only the session-scoped binding.
-- The composite key also keeps every attachment ordinal scoped to one question version.

CREATE INDEX qa_question_attachment_question
    ON public.qa_question_attachment (question_version_id, ordinal);

-- Message deletion and archive transitions advance the history revision under the session lock;
-- stream_seq is advanced only through the QA mutation port used by stream event writers.
COMMENT ON COLUMN public.qa_session.last_message_delete_revision IS
    'Monotonic delete watermark checked by SSE before dispatching private batches';
COMMENT ON COLUMN public.qa_session.stream_seq IS
    'Single writer stream sequence updated only by QaMutationPort.nextStreamSeqInTx';
