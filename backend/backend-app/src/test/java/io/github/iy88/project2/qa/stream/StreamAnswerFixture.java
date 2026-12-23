package io.github.iy88.project2.qa.stream;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Persist the path shared by the publishing and subscribing instances. */
public final class StreamAnswerFixture {
    private StreamAnswerFixture() { }

    public static void insert(JdbcTemplate jdbc, UUID session, UUID owner, UUID answer) {
        UUID question = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}')
                """, session, owner);
        jdbc.update("""
                INSERT INTO public.qa_question_version (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'question')
                """, question, session, question);
        jdbc.update("""
                INSERT INTO public.qa_answer_version (id, session_id, question_version_id, version_no, state)
                VALUES (?, ?, ?, 1, 'RUNNING')
                """, answer, session, question);
    }
}
