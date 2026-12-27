package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.call.QaLlmTrace;
import jakarta.persistence.EntityManager;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class QaGenerationBridgeConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withPropertyValues("DASHSCOPE_GENERAL_MODEL=qwen3.8-flash", "LLM_VERIFIED_IMAGE_TOKEN_BOUND=2562")
            .withUserConfiguration(QaGenerationBridgeConfiguration.class);

    @Test
    void startsWithoutRetrievalAndMediaPortsAndInstallsNoStandIns() {
        runner.withPropertyValues("APP_ROLE=worker").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeanProvider(RagPipeline.class).getIfAvailable()).isNull();
        });
    }

    @Test
    void assemblesRagPipelineWithTraceAndContentReaders() {
        runner.withPropertyValues("APP_ROLE=worker")
                .withBean(EvidenceSearchPort.class, () -> new EvidenceSearchPort() {
                    @Override
                    public EvidenceSearchPort.ChannelResults searchByChannel(EvidenceSearchPort.Query query) {
                        return new EvidenceSearchPort.ChannelResults(List.of());
                    }
                })
                .withBean(QaMediaPort.class, () -> mock(QaMediaPort.class))
                .withBean(EntityManager.class, () -> mock(EntityManager.class))
                .withBean(QaLlmTrace.class, () -> mock(QaLlmTrace.class))
                .withBean(QaPorts.ContentReader.class, () -> mock(QaPorts.ContentReader.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RagPipeline.class);
                });
    }

    @Test
    void ragPipelineIsAbsentOutsideTheWorkerRole() {
        runner.withPropertyValues("APP_ROLE=api")
                .withBean(EvidenceSearchPort.class, () -> new EvidenceSearchPort() {
                    @Override
                    public EvidenceSearchPort.ChannelResults searchByChannel(EvidenceSearchPort.Query query) {
                        return new EvidenceSearchPort.ChannelResults(List.of());
                    }
                })
                .withBean(QaMediaPort.class, () -> mock(QaMediaPort.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeanProvider(RagPipeline.class).getIfAvailable()).isNull();
                });
    }
}
