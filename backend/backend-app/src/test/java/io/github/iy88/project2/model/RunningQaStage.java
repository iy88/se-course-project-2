package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.qa.QaGenerationOptions;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

record RunningQaStage(UUID generationId, UUID taskId, UUID itemId, UUID actorId, UUID answerId,
        UUID requestId, UUID streamAttemptId, long executionEpoch) {
    static RunningQaStage insert(JdbcTemplate jdbc, Instant startedAt) {
        var stage = new RunningQaStage(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 2L);
        UUID sessionId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        var options = QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                QaGenerationOptions.Policy.dashScopeVerified());
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}')
                """, sessionId, stage.actorId());
        jdbc.update("""
                INSERT INTO public.qa_question_version (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'Synthetic streaming question')
                """, questionId, sessionId, questionId);
        jdbc.update("""
                INSERT INTO public.qa_answer_version (id, session_id, question_version_id, version_no, state)
                VALUES (?, ?, ?, 1, 'RUNNING')
                """, stage.answerId(), sessionId, questionId);
        jdbc.update("UPDATE public.qa_session SET active_answer_id = ? WHERE id = ?", stage.answerId(), sessionId);
        jdbc.update("""
                INSERT INTO public.qa_generation (id, session_id, question_version_id, answer_version_id, actor_id,
                    access_level, request_id, payload_hash, state, stage, stage_revision, active_model_task_id,
                    stream_attempt_id, stream_producer_execution_epoch, execution_epoch, generation_deadline,
                    accepted_at, execution_deadline, requested_query_rewrite_enabled, effective_query_rewrite_enabled,
                    effective_thinking_level, options_version, options_fingerprint)
                VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, 'qa-streaming-fixture', 'RUNNING', 'GENERATE', 4, ?, ?, ?, ?,
                    ?, ?, ?, false, false, 'MEDIUM', ?, ?)
                """, stage.generationId(), sessionId, questionId, stage.answerId(), stage.actorId(), stage.requestId(),
                stage.taskId(), stage.streamAttemptId(), stage.executionEpoch(), stage.executionEpoch(),
                Timestamp.from(startedAt.plusSeconds(120)), Timestamp.from(startedAt), Timestamp.from(startedAt.plusSeconds(45)),
                options.version(), options.fingerprint());
        jdbc.update("""
                INSERT INTO public.qa_generation_model_stage (task_id, item_id, generation_id, stage_revision,
                    stage, route, execution_epoch, task_state, created_at, updated_at)
                VALUES (?, ?, ?, 4, 'GENERATE', 'model.generate', ?, 'RUNNING', ?, ?)
                """, stage.taskId(), stage.itemId(), stage.generationId(), stage.executionEpoch(),
                Timestamp.from(startedAt), Timestamp.from(startedAt));
        return stage;
    }

    QaModelCalls.QaCall request(UUID callId, ModelCosting.Rates rates, Instant startedAt) {
        return new QaModelCalls.QaCall(taskId, itemId, callId, null, executionEpoch, answerId, requestId,
                "qa-generation", generationId.toString(), "GENERATE", "dashscope", "qwen",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION,
                ModelBudgetPort.Actor.account(actorId), "pricing-v1", rates, 1000L,
                startedAt.plusSeconds(45), "qa-generate-" + callId, 1, null);
    }
}
