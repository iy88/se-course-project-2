package io.github.iy88.project2.runtime;

import io.github.iy88.project2.runtime.outbox.SchedulerOutboxPublisher;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Scheduler readiness requires the exclusive lock, active LISTEN and usable Rabbit publisher. */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
final class SchedulerRoleReadiness implements RoleReadiness {
    private final SchedulerLock lock;
    private final SchedulerOutboxPublisher publisher;

    SchedulerRoleReadiness(SchedulerLock lock, SchedulerOutboxPublisher publisher) {
        this.lock = lock;
        this.publisher = publisher;
    }

    @Override
    public boolean ready() {
        try {
            return lock.checkLock() && publisher.ready();
        } catch (RuntimeException failure) {
            return false;
        }
    }
}
