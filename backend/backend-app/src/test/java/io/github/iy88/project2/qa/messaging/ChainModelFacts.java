package io.github.iy88.project2.qa.messaging;

import io.github.iy88.project2.model.QaModelCalls.QaCall;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;

/** Durable task facts for the simulated provider. The actual gateway records inputs and output. */
final class ChainModelFacts {
    private ChainModelFacts() {
    }

    static void recordAttempt(JdbcTemplate jdbc, QaCall call, GenerationWorkerChainFixture fixture) {
        Timestamp startedAt = Timestamp.from(Instant.now());
        if (call.taskId() != null) {
            start(jdbc, call, fixture.activeStage());
        }
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, provider, model, operation, purpose, started_at, outcome,
                     outbound_state, sent_at, answer_version_id, execution_epoch,
                     input_count, retry_of_call_id, request_key, pricing_version, task_id, item_id)
                VALUES (?, ?, ?, ?, ?, ?, 'PREPARED', 'SENT', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, call.callId(), call.provider(), call.model(), call.operation().name(),
                call.purpose().name(), startedAt, startedAt, call.answerVersionId(),
                call.executionEpoch(), call.inputCount(), call.retryOfCallId(),
                call.requestKey(), call.pricingVersion(), call.taskId(), call.itemId());
    }

    private static void start(JdbcTemplate jdbc, QaCall call, QaGenerationModelStageEntity stage) {
        jdbc.update("""
                INSERT INTO public.model_task (id, caller, request_id, business_ref, operation, stage,
                    provider, model, state, deadline, execution_epoch, payload_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?, ?, ?)
                """, call.taskId(), call.caller(), call.requestId(), call.businessRef(), call.operation().name(),
                call.stage(), call.provider(), call.model(), Timestamp.from(call.deadline()),
                call.executionEpoch(), call.requestKey());
        jdbc.update("""
                INSERT INTO public.model_task_item (id, task_id, ordinal, input_ref, state, attempt_count)
                VALUES (?, ?, 0, ?, 'RUNNING', 1)
                """, call.itemId(), call.taskId(), call.businessRef());
        jdbc.update("""
                INSERT INTO public.qa_generation_model_stage (task_id, item_id, generation_id,
                    stage_revision, stage, route, execution_epoch, task_state, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'RUNNING', clock_timestamp(), clock_timestamp())
                """, stage.taskId(), stage.itemId(), stage.generationId(), stage.stageRevision(),
                stage.stage().name(), stage.route(), stage.executionEpoch());
    }

    static void complete(JdbcTemplate jdbc, QaCall call, GenerationCompletionReceipt receipt) {
        String result = call.callId().toString();
        jdbc.update("UPDATE public.model_task_item SET state = 'SUCCEEDED', result_ref = ? WHERE id = ?",
                result, call.itemId());
        jdbc.update("UPDATE public.model_task SET state = 'SUCCEEDED', result_ref = ?, ended_at = clock_timestamp()"
                + " WHERE id = ?", result, call.taskId());
        jdbc.update("UPDATE public.qa_generation_model_stage SET task_state = 'SUCCEEDED', result_ref = ?"
                + " WHERE task_id = ?", result, call.taskId());
        jdbc.update("""
                INSERT INTO public.model_completion_receipt (task_id, generation_id, attempt_id,
                    producer_execution_epoch, final_batch_no) VALUES (?, ?, ?, ?, ?)
                """, receipt.taskId(), receipt.generationId(), receipt.attemptId(),
                receipt.producerExecutionEpoch(), receipt.finalBatchNo());
    }
}
