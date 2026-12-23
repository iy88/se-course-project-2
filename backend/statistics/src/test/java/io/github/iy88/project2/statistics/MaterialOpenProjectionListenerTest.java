package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.iy88.project2.core.async.runtime.RecoveryRequested;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MaterialOpenProjectionListenerTest {
    private final MaterialOpenProjectionWorker worker = mock(MaterialOpenProjectionWorker.class);
    private final ApplicationContextRunner workerContext = new ApplicationContextRunner()
            .withBean(MaterialOpenProjector.class, () -> mock(MaterialOpenProjector.class))
            .withUserConfiguration(MaterialOpenProjectionConfiguration.class,
                    MaterialOpenProjectionWorker.class, MaterialOpenProjectionListener.class);

    @Test
    void wakesTheProjectionWorkerOnRecoveryHint() {
        new MaterialOpenProjectionListener(worker).recoveryRequested(new RecoveryRequested(UUID.randomUUID()));

        verify(worker).wake();
    }

    @Test
    void workerProjectionBeansRequireTheWorkerRole() {
        workerContext.withPropertyValues("APP_ROLE=api").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(MaterialOpenProjectionWorker.class);
            assertThat(context).doesNotHaveBean(MaterialOpenProjectionListener.class);
        });
        workerContext.withPropertyValues("APP_ROLE=worker").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(MaterialOpenProjectionWorker.class);
            assertThat(context).hasSingleBean(MaterialOpenProjectionListener.class);
        });
    }
}
