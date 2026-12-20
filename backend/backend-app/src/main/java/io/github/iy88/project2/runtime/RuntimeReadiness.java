package io.github.iy88.project2.runtime;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class RuntimeReadiness {
    private final AtomicBoolean acceptingTraffic = new AtomicBoolean();

    @EventListener(ApplicationReadyEvent.class)
    public void applicationReady() {
        acceptingTraffic.set(true);
    }

    @EventListener(ContextClosedEvent.class)
    public void contextClosed() {
        acceptingTraffic.set(false);
    }

    void markReady() {
        acceptingTraffic.set(true);
    }

    void markStopping() {
        acceptingTraffic.set(false);
    }

    boolean acceptingTraffic() {
        return acceptingTraffic.get();
    }
}
