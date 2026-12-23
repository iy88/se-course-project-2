-- Read-only integrity inventory for the current V1—V10 consolidated baseline. Every violation
-- count must be zero; this script never writes or auto-deletes rows.

SELECT 'qa_question_parent_answer_missing' AS check_name, count(*) AS violations
FROM public.qa_question_version q
LEFT JOIN public.qa_answer_version a
    ON a.session_id = q.session_id AND a.id = q.parent_answer_id
WHERE q.parent_answer_id IS NOT NULL AND a.id IS NULL
UNION ALL
SELECT 'qa_question_attachment_session_mismatch', count(*)
FROM public.qa_question_attachment qa
LEFT JOIN public.qa_attachment a ON a.id = qa.attachment_id AND a.session_id = qa.session_id
WHERE a.id IS NULL
UNION ALL
SELECT 'qa_attachment_upload_confirmed_mismatch', count(*)
FROM public.qa_attachment_upload u
LEFT JOIN public.qa_attachment a
    ON a.session_id = u.session_id AND a.id = u.confirmed_attachment_id
WHERE u.confirmed_attachment_id IS NOT NULL AND a.id IS NULL
UNION ALL
SELECT 'qa_generation_question_mismatch', count(*)
FROM public.qa_generation g
LEFT JOIN public.qa_question_version q ON q.id = g.question_version_id AND q.session_id = g.session_id
WHERE q.id IS NULL
UNION ALL
SELECT 'qa_generation_answer_mismatch', count(*)
FROM public.qa_generation g
LEFT JOIN public.qa_answer_version a
    ON a.id = g.answer_version_id AND a.session_id = g.session_id
   AND a.question_version_id = g.question_version_id
WHERE a.id IS NULL
UNION ALL
SELECT 'qa_generation_options_invalid', count(*)
FROM public.qa_generation g
WHERE g.requested_query_rewrite_enabled IS NULL
   OR (g.requested_thinking_level IS NOT NULL
       AND g.requested_thinking_level NOT IN ('OFF', 'LOW', 'MEDIUM', 'HIGH'))
   OR (g.effective_query_rewrite_enabled IS NOT NULL
       AND g.effective_thinking_level IN ('OFF', 'LOW', 'MEDIUM', 'HIGH')
       AND (g.options_version = 'qa-generation-options-v2' OR g.options_version LIKE 'qa-generation-options-v2:_%') AND btrim(g.options_fingerprint) <> '') IS NOT TRUE
UNION ALL
SELECT 'qa_attachment_session_missing', count(*)
FROM public.qa_attachment a
LEFT JOIN public.qa_session session ON session.id = a.session_id
WHERE session.id IS NULL
UNION ALL
SELECT 'qa_attachment_upload_session_missing', count(*)
FROM public.qa_attachment_upload u
LEFT JOIN public.qa_session session ON session.id = u.session_id
WHERE session.id IS NULL
UNION ALL
SELECT 'qa_generation_context_question_mismatch', count(*)
FROM public.qa_generation_context c
LEFT JOIN public.qa_question_version q
    ON q.session_id = c.session_id AND q.id = c.question_version_id
WHERE c.question_version_id IS NOT NULL AND q.id IS NULL
UNION ALL
SELECT 'qa_generation_context_answer_mismatch', count(*)
FROM public.qa_generation_context c
LEFT JOIN public.qa_answer_version a
    ON a.session_id = c.session_id AND a.id = c.answer_version_id
WHERE c.answer_version_id IS NOT NULL AND a.id IS NULL
UNION ALL
SELECT 'qa_citation_duplicate_ordinal', count(*)
FROM (
    SELECT answer_version_id, ordinal
    FROM public.qa_citation
    GROUP BY answer_version_id, ordinal
    HAVING count(*) > 1
) duplicate_rows
UNION ALL
SELECT 'qa_citation_ordinal_invalid', count(*)
FROM public.qa_citation c
WHERE (c.ordinal >= 0) IS NOT TRUE
UNION ALL
SELECT 'qa_citation_answer_missing', count(*)
FROM public.qa_citation c
LEFT JOIN public.qa_answer_version a ON a.id = c.answer_version_id
WHERE a.id IS NULL
UNION ALL
SELECT 'qa_answer_basis_answer_missing', count(*)
FROM public.qa_answer_basis b
LEFT JOIN public.qa_answer_version a ON a.id = b.answer_version_id
WHERE a.id IS NULL
UNION ALL
SELECT 'qa_answer_basis_material_missing', count(*)
FROM public.qa_answer_basis b
WHERE b.material_id IS NULL
UNION ALL
SELECT 'qa_answer_basis_material_mismatch', count(*)
FROM public.qa_answer_basis b
JOIN public.material_version v ON v.id = b.material_version_id
WHERE b.material_id IS NOT NULL AND v.material_id IS DISTINCT FROM b.material_id
UNION ALL
SELECT 'qa_message_answer_missing', count(*)
FROM public.qa_llm_message m
LEFT JOIN public.qa_answer_version a ON a.id = m.answer_version_id
WHERE m.answer_version_id IS NOT NULL AND a.id IS NULL
UNION ALL
SELECT 'qa_message_sealed_status_mismatch', count(*)
FROM public.qa_llm_message m
WHERE (m.message_status IN ('COMPLETED', 'FAILED', 'UNKNOWN')) <> (m.sealed_at IS NOT NULL)
UNION ALL
SELECT 'qa_message_thinking_empty', count(*)
FROM public.qa_llm_message m
WHERE m.thinking = ''
UNION ALL
SELECT 'qa_message_trace_unsafe', count(*)
FROM public.qa_llm_message m
WHERE NOT public.qa_llm_text_is_trace_safe(m.content)
   OR (m.thinking IS NOT NULL AND NOT public.qa_llm_text_is_trace_safe(m.thinking))
UNION ALL
SELECT 'qa_message_source_mismatch', count(*)
FROM public.qa_llm_message m
WHERE (m.answer_version_id IS NOT NULL) <> (m.source = 'ASSISTANT_OUTPUT')
   OR (m.answer_version_id IS NOT NULL AND m.role <> 'ASSISTANT')
   OR (m.source = 'PLAN_OUTPUT' AND (m.role <> 'ASSISTANT' OR m.answer_version_id IS NOT NULL))
UNION ALL
SELECT 'qa_llm_call_attempt_missing', count(*)
FROM public.qa_llm_call c
LEFT JOIN public.model_attempt a ON a.call_id = c.call_id
WHERE a.call_id IS NULL
UNION ALL
SELECT 'qa_llm_call_output_missing', count(*)
FROM public.qa_llm_call c
LEFT JOIN public.qa_llm_message m ON m.message_id = c.output_message_id
WHERE c.output_message_id IS NOT NULL AND m.message_id IS NULL
UNION ALL
SELECT 'qa_llm_call_output_status_mismatch', count(*)
FROM public.qa_llm_call c
WHERE (c.output_status = 'NONE') <> (c.output_message_id IS NULL)
UNION ALL
SELECT 'qa_llm_call_unsent_output_binding', count(*)
FROM public.qa_llm_call c
LEFT JOIN public.model_attempt a ON a.call_id = c.call_id
WHERE c.output_message_id IS NOT NULL
  AND (c.call_status IN ('PREPARED', 'OUTBOUND_AUTHORIZED')
       OR a.call_id IS NULL
       OR a.outbound_state <> 'SENT'
       OR a.sent_at IS NULL)
UNION ALL
SELECT 'qa_llm_call_output_complete_unsealed', count(*)
FROM public.qa_llm_call c
JOIN public.qa_llm_message m ON m.message_id = c.output_message_id
WHERE c.output_status = 'COMPLETE'
  AND (m.message_status <> 'COMPLETED' OR m.sealed_at IS NULL)
UNION ALL
SELECT 'qa_stream_event_answer_mismatch', count(*)
FROM public.qa_stream_event e
LEFT JOIN public.qa_session session ON session.id = e.session_id
LEFT JOIN public.qa_answer_version a ON a.id = e.answer_version_id AND a.session_id = e.session_id
WHERE session.id IS NULL OR (e.answer_version_id IS NOT NULL AND a.id IS NULL)
UNION ALL
SELECT 'qa_stream_event_delta_contract_violation', count(*)
FROM public.qa_stream_event e
WHERE e.event_type = 'delta'
  AND (
      e.payload - ARRAY['answerVersionId', 'channel', 'textAppend'] = '{}'::jsonb
      AND jsonb_typeof(e.payload->'answerVersionId') = 'string'
      AND e.payload->>'answerVersionId' = e.answer_version_id::text
      AND jsonb_typeof(e.payload->'channel') = 'string'
      AND e.payload->>'channel' IN ('CONTENT', 'THINKING')
      AND jsonb_typeof(e.payload->'textAppend') = 'string'
      AND e.payload->>'textAppend' <> ''
  ) IS NOT TRUE
UNION ALL
SELECT 'qa_stream_batch_generation_missing', count(*)
FROM public.qa_stream_batch b
LEFT JOIN public.qa_generation g ON g.id = b.generation_id
WHERE g.id IS NULL
UNION ALL
SELECT 'model_attempt_task_missing', count(*)
FROM public.model_attempt a
LEFT JOIN public.model_task t ON t.id = a.task_id
WHERE a.task_id IS NOT NULL AND t.id IS NULL
UNION ALL
SELECT 'model_attempt_task_item_mismatch', count(*)
FROM public.model_attempt a
LEFT JOIN public.model_task_item i
    ON i.task_id = a.task_id AND i.id = a.item_id
WHERE a.item_id IS NOT NULL AND i.id IS NULL
UNION ALL
SELECT 'model_attempt_retry_missing', count(*)
FROM public.model_attempt a
LEFT JOIN public.model_attempt prior ON prior.call_id = a.retry_of_call_id
WHERE a.retry_of_call_id IS NOT NULL AND prior.call_id IS NULL
UNION ALL
SELECT 'model_completion_receipt_task_missing', count(*)
FROM public.model_completion_receipt r
LEFT JOIN public.model_task t ON t.id = r.task_id
WHERE t.id IS NULL
UNION ALL
SELECT 'model_completion_receipt_stream_attempt_mismatch', count(*)
FROM public.model_completion_receipt r
JOIN public.qa_generation g ON g.id = r.generation_id
WHERE g.stream_attempt_id IS DISTINCT FROM r.attempt_id
   OR g.stream_producer_execution_epoch IS DISTINCT FROM r.producer_execution_epoch
UNION ALL
SELECT 'qa_feedback_evidence_scope_mismatch', count(*)
FROM public.qa_feedback_evidence e
LEFT JOIN public.qa_answer_version a
    ON a.id = e.answer_version_id AND a.session_id = e.session_id
   AND a.question_version_id = e.question_version_id
WHERE a.id IS NULL
UNION ALL
SELECT 'qa_feedback_evidence_citation_shape_or_owner', count(*)
FROM public.qa_feedback_evidence e
WHERE jsonb_typeof(e.citation_ids) <> 'array'
   OR EXISTS (
       SELECT 1
       FROM jsonb_array_elements(
           CASE WHEN jsonb_typeof(e.citation_ids) = 'array' THEN e.citation_ids
                ELSE '[]'::jsonb END) AS citation(item)
       WHERE jsonb_typeof(item) <> 'string'
          OR NOT EXISTS (
              SELECT 1 FROM public.qa_citation c
              WHERE c.answer_version_id = e.answer_version_id
                AND c.citation_id = CASE WHEN pg_input_is_valid(item #>> '{}', 'uuid')
                                         THEN (item #>> '{}')::uuid END
          )
   )
UNION ALL
SELECT 'feedback_qa_scope_mismatch', count(*)
FROM public.feedback f
LEFT JOIN public.qa_answer_version a ON a.id = f.qa_answer_version_id
LEFT JOIN public.qa_question_version q ON q.id = f.qa_question_version_id
WHERE f.target_type IN ('ANSWER', 'CITATION')
  AND (
      (a.id IS NULL AND q.id IS NOT NULL)
      OR (a.id IS NOT NULL AND (
          a.question_version_id IS DISTINCT FROM f.qa_question_version_id
          OR EXISTS (
              SELECT 1 FROM unnest(f.qa_citation_ids) AS citation(id)
              WHERE NOT EXISTS (
                  SELECT 1 FROM public.qa_citation c
                  WHERE c.citation_id = citation.id AND c.answer_version_id = a.id
              )
          )
          OR EXISTS (
              SELECT 1 FROM unnest(f.qa_material_ids) AS material(id)
              WHERE NOT EXISTS (
                  SELECT 1 FROM public.qa_citation c
                  WHERE c.material_id = material.id AND c.answer_version_id = a.id
              )
          )
      ))
  )
UNION ALL
SELECT 'student_question_projection_activity_mismatch', count(*)
FROM public.student_question_projection p
WHERE (EXISTS (SELECT 1 FROM public.qa_question_activity a WHERE a.event_id = p.event_id)
       AND NOT EXISTS (
           SELECT 1 FROM public.qa_question_activity a
           WHERE a.event_id = p.event_id
             AND a.session_id = p.session_id AND a.question_id = p.question_id
       ))
   OR (NOT EXISTS (SELECT 1 FROM public.qa_question_activity a WHERE a.event_id = p.event_id)
       AND EXISTS (
           SELECT 1 FROM public.qa_question_activity a
           WHERE a.session_id = p.session_id AND a.question_id = p.question_id
       ))
UNION ALL
SELECT 'account_reset_event_scope_mismatch', count(*)
FROM public.account_llm_quota_reset_event e
WHERE (e.reset_scope = 'SELECTED') <> (e.account_id IS NOT NULL)
   OR (e.reset_scope = 'SELECTED') <> (e.old_account_reset_epoch IS NOT NULL)
   OR (e.reset_scope = 'SELECTED') <> (e.new_account_reset_epoch IS NOT NULL)
   OR (e.reset_scope = 'SELECTED') <> (e.batch_id IS NOT NULL)
   OR (e.reset_scope = 'SELECTED' AND e.new_global_reset_epoch <> e.old_global_reset_epoch)
   OR (e.reset_scope = 'SELECTED'
       AND e.new_account_reset_epoch <> e.old_account_reset_epoch + 1)
   OR (e.reset_scope IN ('ALL', 'POLICY')
       AND e.new_global_reset_epoch <> e.old_global_reset_epoch + 1)
ORDER BY check_name;


-- Historical snapshots and prior producers need not match current external state.
SELECT 'qa_answer_basis_material_version_missing' AS observation, count(*)
FROM public.qa_answer_basis b
LEFT JOIN public.material_version v ON v.id = b.material_version_id
WHERE v.id IS NULL
UNION ALL
SELECT 'qa_stream_batch_historical_producer', count(*)
FROM public.qa_stream_batch b
JOIN public.qa_generation g ON g.id = b.generation_id
WHERE g.stream_attempt_id IS DISTINCT FROM b.attempt_id
   OR g.stream_producer_execution_epoch IS DISTINCT FROM b.producer_execution_epoch;

-- Informational current-shape observations (counts only; no content or keys).
SELECT 'qa_stream_event_shapes' AS observation,
       count(*) FILTER (WHERE event_type = 'delta')
           AS delta_rows,
       count(*) FILTER (WHERE event_type = 'delta' AND payload ? 'channel')
           AS channel_delta_rows,
       count(*) AS total_rows
FROM public.qa_stream_event;

SELECT 'qa_bytea_columns' AS observation, count(*) AS bytea_columns
FROM information_schema.columns
WHERE table_schema = 'public' AND table_name LIKE 'qa_%' AND data_type = 'bytea';
