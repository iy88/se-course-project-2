package io.github.iy88.project2.semantic.maintenance;

import io.github.iy88.project2.semantic.SemanticRetention;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
class SemanticRetentionScheduler {
    private final SemanticRetention retention;

    SemanticRetentionScheduler(SemanticRetention retention) {
        this.retention = retention;
    }

    @Scheduled(fixedDelay = 60_000)
    void prune() {
        retention.retryEvictions();
        retention.prune();
    }
}
