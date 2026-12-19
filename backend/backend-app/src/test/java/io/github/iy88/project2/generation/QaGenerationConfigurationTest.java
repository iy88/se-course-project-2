package io.github.iy88.project2.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.GenerationTimeoutScanner;
import io.github.iy88.project2.qa.generation.GenerationWork;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

class QaGenerationConfigurationTest {
    private final QaGenerationConfiguration configuration = new QaGenerationConfiguration();
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final GenerationOutbox outbox = mock(GenerationOutbox.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final GenerationStreamPort stream = mock(GenerationStreamPort.class);
    private final GenerationWork work = context -> io.github.iy88.project2.qa.generation.GenerationWorkResult.completed();

    @Test
    void missingSessionSliceKeepsApplicationStartableWithoutStandIns() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        assertThat(configuration.generationStreamPort(beans.getBeanProvider(StreamWriter.class), generations,
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(QaPorts.ContentReader.class),
                beans.getBeanProvider(QaPorts.UsageProjection.class),
                mock(io.github.iy88.project2.qa.generation.GenerationCompletionReceipt.Reader.class))).isNull();
        assertThat(configuration.generationWorker(beans.getBeanProvider(TransactionRunner.class), generations,
                contexts, outbox, beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(GenerationStreamPort.class),
                beans.getBeanProvider(GenerationWork.class), beans.getBeanProvider(Clock.class),
                new MockEnvironment())).isNull();
        assertThat(configuration.generationTimeoutScanner(beans.getBeanProvider(GenerationWorker.class)))
                .isNull();
    }

    @Test
    void realDependenciesWireWorkerStreamPortAndTimeoutScanner() {
        StreamWriter writer = mock(StreamWriter.class);
        TransactionRunner transactions = java.util.function.Supplier::get;
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T00:00:00Z"), ZoneOffset.UTC);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("writer", writer);
        beans.addBean("mutations", mutations);
        beans.addBean("transactions", transactions);
        beans.addBean("work", work);
        beans.addBean("clock", clock);
        GenerationStreamPort adapter = configuration.generationStreamPort(
                beans.getBeanProvider(StreamWriter.class), generations,
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(QaPorts.ContentReader.class),
                beans.getBeanProvider(QaPorts.UsageProjection.class),
                mock(io.github.iy88.project2.qa.generation.GenerationCompletionReceipt.Reader.class));
        assertThat(adapter).isNotNull();
        beans.addBean("streamPort", adapter);
        GenerationWorker worker = configuration.generationWorker(
                beans.getBeanProvider(TransactionRunner.class), generations, contexts, outbox,
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(GenerationStreamPort.class),
                beans.getBeanProvider(GenerationWork.class), beans.getBeanProvider(Clock.class),
                new MockEnvironment());
        assertThat(worker).isNotNull();
        beans.addBean("worker", worker);
        assertThat(configuration.generationTimeoutScanner(beans.getBeanProvider(GenerationWorker.class)))
                .isInstanceOf(GenerationTimeoutScanner.class);
    }
}
