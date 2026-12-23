package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.stream.AfterCommitStreamWake;
import io.github.iy88.project2.qa.stream.GenerationStreamCallback;
import io.github.iy88.project2.qa.stream.JpaAnswerBasisRepository;
import io.github.iy88.project2.qa.stream.JpaContentReader;
import io.github.iy88.project2.qa.stream.JpaOutputMessageStore;
import io.github.iy88.project2.qa.stream.SseSettings;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.StreamWakePublisher;
import io.github.iy88.project2.qa.stream.StreamWriter;
import io.github.iy88.project2.qa.stream.StreamRetentionService;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

class StreamConfigurationTest {
    @Test
    void apiOwnsWakeSubscriptionAndSseLeasesAndBothRolesPublishWakeAfterCommit() {
        var runner = context();

        runner.withPropertyValues("APP_ROLE=api").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(RedisStreamWakeSubscriber.class);
            assertThat(context).hasSingleBean(QaPorts.StreamLeasePort.class);
            assertThat(context).hasSingleBean(RedisStreamLeaseStore.class);
            assertThat(context).hasSingleBean(SseSubscriptionService.class);
            assertThat(context).hasSingleBean(SseSettings.class);
            assertThat(context).hasSingleBean(StreamWakePublisher.class);
            assertThat(context).hasSingleBean(AfterCommitStreamWake.class);
            assertThat(context).hasSingleBean(QaPorts.QaEventPort.class);
            assertThat(context).hasSingleBean(JpaAnswerBasisRepository.class);
            assertThat(context).hasSingleBean(JpaContentReader.class);
            assertThat(context).hasSingleBean(JpaOutputMessageStore.class);
            assertThat(context).doesNotHaveBean(StreamWriter.class);
            assertThat(context).doesNotHaveBean(GenerationStreamCallback.class);
        });

        runner.withPropertyValues("APP_ROLE=worker").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(StreamWakePublisher.class);
            assertThat(context).hasSingleBean(AfterCommitStreamWake.class);
            assertThat(context).hasSingleBean(StreamWriter.class);
            assertThat(context).hasSingleBean(GenerationStreamCallback.class);
            assertThat(context).hasSingleBean(QaPorts.QaEventPort.class);
            assertThat(context).doesNotHaveBean(RedisStreamWakeSubscriber.class);
            assertThat(context).doesNotHaveBean(QaPorts.StreamLeasePort.class);
            assertThat(context).doesNotHaveBean(SseSubscriptionService.class);
            assertThat(context).doesNotHaveBean(SseSettings.class);
        });

        runner.withPropertyValues("APP_ROLE=scheduler").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(StreamRetentionService.class);
            assertThat(context).hasSingleBean(QaStreamRetentionScheduler.class);
            assertThat(context).doesNotHaveBean(StreamWriter.class);
            assertThat(context).doesNotHaveBean(GenerationStreamCallback.class);
            assertThat(context).doesNotHaveBean(SseSubscriptionService.class);
        });
    }

    private static ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withUserConfiguration(StreamConfiguration.class, QaStreamRetentionScheduler.class)
                .withBean(EntityManager.class, () -> mock(EntityManager.class))
                .withBean(MaterialSourcePorts.class, () -> mock(MaterialSourcePorts.class))
                .withBean(StatefulRedisConnection.class,
                        () -> mock(StatefulRedisConnection.class, RETURNS_DEEP_STUBS))
                .withBean(RedisClient.class, () -> mock(RedisClient.class))
                .withBean(QaPorts.QaReadPort.class, () -> mock(QaPorts.QaReadPort.class))
                .withBean(QaPorts.QaMutationPort.class, () -> mock(QaPorts.QaMutationPort.class))
                .withBean(QaGenerationRepository.class, () -> mock(QaGenerationRepository.class))
                .withBean(GenerationCompletionReceipt.Reader.class,
                        () -> mock(GenerationCompletionReceipt.Reader.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withPropertyValues("REDIS_NAMESPACE=project2:test");
    }
}
