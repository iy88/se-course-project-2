package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.qa.QaSessionTitles;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** Best effort after commit. Never queue private answer text or slow down delivery of the answer. */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public final class QaTitleWorker implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(QaTitleWorker.class);
    private final QaModelCallGateway gateway;
    private final QaSessionTitles titles;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), Thread.ofVirtual().name("qa-title-", 0).factory());

    public QaTitleWorker(QaModelCallGateway gateway, QaSessionTitles titles) {
        this.gateway = gateway;
        this.titles = titles;
    }

    @TransactionalEventListener
    public void completed(QaSessionTitles.Request request) {
        try {
            executor.execute(() -> generate(request));
        } catch (RejectedExecutionException busy) {
            LOG.debug("Title slots full, retaining first-question summary");
        }
    }

    void generate(QaSessionTitles.Request request) {
        try {
            titles.load(request).ifPresent(input -> {
                String title = gateway.title(input, () -> {
                    if (!titles.current(input)) {
                        throw new IllegalStateException("First turn no longer current");
                    }
                });
                titles.save(input, title);
            });
        } catch (RuntimeException failure) {
            LOG.warn("Retaining first-question summary after title failure ({})", failure.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
