package io.github.iy88.project2.material;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.material.extraction.MaterialExtractionRecovery;
import io.github.iy88.project2.material.extraction.MaterialExtractionRecoveryScheduler;
import io.github.iy88.project2.material.upload.MaterialCleanupRecovery;
import io.github.iy88.project2.material.upload.MaterialCleanupRecoveryScheduler;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MaterialTaskRoleTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(MaterialExtractionRecovery.class, () -> mock(MaterialExtractionRecovery.class))
            .withBean(MaterialCleanupRecovery.class, () -> mock(MaterialCleanupRecovery.class))
            .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
            .withUserConfiguration(MaterialExtractionRecoveryScheduler.class,
                    MaterialCleanupRecoveryScheduler.class);

    @Test
    void schedulerRoleCreatesOnlyRecoverySchedulers() {
        runner.withPropertyValues("APP_ROLE=scheduler").run(context -> {
            assertThat(context).hasSingleBean(MaterialExtractionRecoveryScheduler.class);
            assertThat(context).hasSingleBean(MaterialCleanupRecoveryScheduler.class);
        });
    }

    @Test
    void workerNeverScansForBusinessWork() {
        runner.withPropertyValues("APP_ROLE=worker").run(context -> {
            assertThat(context).doesNotHaveBean(MaterialExtractionRecoveryScheduler.class);
            assertThat(context).doesNotHaveBean(MaterialCleanupRecoveryScheduler.class);
        });
    }

    @Test
    void missingRoleDoesNotScheduleRecovery() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(MaterialExtractionRecoveryScheduler.class);
            assertThat(context).doesNotHaveBean(MaterialCleanupRecoveryScheduler.class);
        });
    }
}
