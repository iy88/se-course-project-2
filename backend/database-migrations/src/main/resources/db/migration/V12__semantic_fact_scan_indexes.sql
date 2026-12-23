CREATE INDEX learning_visit_semantic_section_history
    ON public.learning_visit (account_id, occurred_at DESC, visit_id DESC)
    WHERE section_id IS NOT NULL;
