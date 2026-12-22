package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.model.JpaModelAttemptStore;
import io.github.iy88.project2.model.ModelAttemptStore;
import io.github.iy88.project2.model.ModelCompletionReceipt;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
record CompletionReceiptReader(ModelAttemptStore attempts) implements GenerationCompletionReceipt.Reader {
    @Bean
    static ModelAttemptStore modelAttemptStore(EntityManager entities) {
        return new JpaModelAttemptStore(entities);
    }

    @Override
    public Optional<GenerationCompletionReceipt> findCompletionReceiptByTaskId(UUID id) {
        return attempts.findCompletionReceipt(id).map(CompletionReceiptReader::project);
    }

    @Override
    public Optional<GenerationCompletionReceipt> findLatestCompletionReceipt(UUID id) {
        return attempts.findLatestCompletionReceipt(id).map(CompletionReceiptReader::project);
    }

    private static GenerationCompletionReceipt project(ModelCompletionReceipt receipt) {
        return new GenerationCompletionReceipt(receipt.generationId(), receipt.taskId(), receipt.attemptId(),
                receipt.producerExecutionEpoch(), receipt.finalBatchNo());
    }
}
