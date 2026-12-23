package io.github.iy88.project2.stream;

import io.github.iy88.project2.qa.stream.StreamRetentionService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scheduler role bounded cleanup for expired QA stream event prefixes. */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
public class QaStreamRetentionScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(QaStreamRetentionScheduler.class);
    private final StreamRetentionService retention;

    public QaStreamRetentionScheduler(StreamRetentionService retention) {
        this.retention = retention;
    }

    @Scheduled(fixedDelay = 60_000L)
    public void prune() {
        try {
            int removed = retention.pruneExpiredOnce();
            if (removed > 0) {
                LOG.debug("Pruned {} expired QA stream events", removed);
            }
        } catch (RuntimeException failure) {
            LOG.warn("QA stream retention pass failed ({})", failure.getClass().getSimpleName());
        }
    }
}
