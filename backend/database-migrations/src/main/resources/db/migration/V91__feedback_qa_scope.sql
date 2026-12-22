-- Only opaque references are retained here. QA owns all bound message and citation content.
ALTER TABLE public.feedback
    DROP CONSTRAINT feedback_target_type_check,
    DROP CONSTRAINT feedback_feedback_type_check,
    ADD COLUMN qa_question_version_id uuid,
    ADD COLUMN qa_answer_version_id uuid,
    ADD COLUMN qa_citation_ids uuid[],
    ADD COLUMN qa_material_ids uuid[],
    ADD CONSTRAINT feedback_target_pair CHECK ((target_type, feedback_type) IN (
        ('COURSE', 'COURSE_METADATA'), ('CHAPTER', 'CHAPTER_METADATA'),
        ('SECTION', 'SECTION_CONTENT'), ('MATERIAL', 'MATERIAL_CONTENT'),
        ('ANSWER', 'ANSWER_ERROR'), ('CITATION', 'CITATION_ISSUE'))),
    ADD CONSTRAINT feedback_qa_scope CHECK (CASE WHEN target_type IN ('ANSWER', 'CITATION') THEN
        qa_question_version_id IS NOT NULL AND qa_answer_version_id IS NOT NULL
        AND qa_citation_ids IS NOT NULL AND qa_material_ids IS NOT NULL
        AND array_position(qa_citation_ids, NULL) IS NULL AND array_position(qa_material_ids, NULL) IS NULL
        AND target_course_id IS NULL AND target_content_id IS NULL AND target_file_id IS NULL
        AND (assignee_id IS NULL OR lower(assignee_role) = 'admin')
        AND CASE WHEN target_type = 'ANSWER' THEN target_id = qa_answer_version_id
                 ELSE target_id = ANY(qa_citation_ids) END
    ELSE qa_question_version_id IS NULL AND qa_answer_version_id IS NULL
        AND qa_citation_ids IS NULL AND qa_material_ids IS NULL END);
