-- Read-only post-migration consistency checks for the current V1—V10 baseline. Every violation
-- count should be zero; informational rows below report current storage counts only. Run after
-- Flyway migrate; no statement writes.

SELECT 'unvalidated_constraints' AS check_name, count(*) AS violations
FROM pg_constraint
WHERE NOT convalidated AND connamespace = 'public'::regnamespace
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
SELECT 'qa_llm_call_trace_attempt_missing', count(*)
FROM public.qa_llm_call c
LEFT JOIN public.qa_llm_call_trace t ON t.call_id = c.call_id
WHERE t.call_id IS NULL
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
SELECT 'qa_citation_answer_missing', count(*)
FROM public.qa_citation c
LEFT JOIN public.qa_answer_version a ON a.id = c.answer_version_id
WHERE a.id IS NULL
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
SELECT 'qa_generation_scope_mismatch', count(*)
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
SELECT 'qa_question_attachment_session_mismatch', count(*)
FROM public.qa_question_attachment qa
LEFT JOIN public.qa_attachment a ON a.id = qa.attachment_id AND a.session_id = qa.session_id
WHERE a.id IS NULL
UNION ALL
SELECT 'qa_stream_event_scope_mismatch', count(*)
FROM public.qa_stream_event e
LEFT JOIN public.qa_session session ON session.id = e.session_id
LEFT JOIN public.qa_answer_version a ON a.id = e.answer_version_id AND a.session_id = e.session_id
WHERE session.id IS NULL OR (e.answer_version_id IS NOT NULL AND a.id IS NULL)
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
SELECT 'qa_stream_batch_generation_missing', count(*)
FROM public.qa_stream_batch b
LEFT JOIN public.qa_generation g ON g.id = b.generation_id
WHERE g.id IS NULL
UNION ALL
SELECT 'model_completion_receipt_stream_attempt_mismatch', count(*)
FROM public.model_completion_receipt r
JOIN public.qa_generation g ON g.id = r.generation_id
WHERE g.stream_attempt_id IS DISTINCT FROM r.attempt_id
   OR g.stream_producer_execution_epoch IS DISTINCT FROM r.producer_execution_epoch
UNION ALL
SELECT 'qa_llm_call_input_ordinal_gap', count(*)
FROM (
    SELECT call_id
    FROM public.qa_llm_call_input
    GROUP BY call_id
    HAVING min(ordinal) <> 0 OR max(ordinal) + 1 <> count(*)
) gaps
UNION ALL
SELECT 'qa_llm_call_input_duplicate_message', count(*)
FROM (
    SELECT call_id, message_id
    FROM public.qa_llm_call_input
    GROUP BY call_id, message_id
    HAVING count(*) > 1
) duplicate_rows
UNION ALL
SELECT 'qa_llm_call_input_object_input_missing', count(*)
FROM public.qa_llm_call_input_object o
LEFT JOIN public.qa_llm_call_input i
    ON i.call_id = o.call_id AND i.ordinal = o.input_ordinal
   AND i.message_id = o.message_id
WHERE i.call_id IS NULL
UNION ALL
SELECT 'qa_llm_call_input_object_offset_outside_content', count(*)
FROM public.qa_llm_call_input_object o
JOIN public.qa_llm_message m ON m.message_id = o.message_id
WHERE o.content_offset > char_length(m.content)
UNION ALL
SELECT 'qa_llm_call_input_object_domain_mismatch', count(*)
FROM public.qa_llm_call_input_object o
WHERE (o.object_domain IN ('QA_ATTACHMENT_ORIGINAL', 'QA_ATTACHMENT_IMAGE')
        AND (o.qa_attachment_object_id IS DISTINCT FROM o.object_id
             OR o.attachment_id IS NULL OR o.material_id IS NOT NULL
             OR o.material_object_id IS NOT NULL
             OR o.material_version_id IS NOT NULL OR o.material_file_id IS NOT NULL))
   OR (o.object_domain IN ('MATERIAL_FILE', 'MATERIAL_IMAGE')
        AND (o.material_object_id IS DISTINCT FROM o.object_id
             OR o.material_id IS NULL
             OR o.qa_attachment_object_id IS NOT NULL OR o.attachment_id IS NOT NULL
             OR o.material_version_id IS NULL OR o.material_file_id IS NULL))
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
SELECT 'qa_bytea_columns', count(*)
FROM information_schema.columns
WHERE table_schema = 'public' AND table_name LIKE 'qa_%' AND data_type = 'bytea'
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

-- Detailed constraint validation inventory for the consolidated QA, model and account baselines.
SELECT conname AS constraint_name, conrelid::regclass::text AS table_name, convalidated
FROM pg_constraint
WHERE connamespace = 'public'::regnamespace
  AND (conname LIKE 'qa_llm_%' OR conname LIKE 'qa_%_fk' OR conname LIKE 'model_%_fk'
       OR conname LIKE 'feedback_qa_%' OR conname LIKE 'account_llm_quota_%_check'
       OR conname IN ('account_llm_quota_command_digest_check',
           'account_llm_quota_command_response_check',
           'account_llm_quota_reset_event_scope_pair',
           'account_llm_quota_reset_event_epoch_step',
           'account_llm_quota_reset_event_positive_epoch',
           'qa_stream_event_delta_contract',
           'qa_feedback_evidence_citation_ids_array',
           'model_attempt_task_item_pair',
           'student_question_projection_activity_guard'))
ORDER BY conname;

-- Current authoritative storage readback counts (no content, keys or signatures).
SELECT 'qa_llm_message' AS table_name, count(*) AS row_count FROM public.qa_llm_message
UNION ALL SELECT 'qa_citation', count(*) FROM public.qa_citation
UNION ALL SELECT 'qa_answer_basis', count(*) FROM public.qa_answer_basis
UNION ALL SELECT 'qa_feedback_evidence', count(*) FROM public.qa_feedback_evidence
ORDER BY table_name;
