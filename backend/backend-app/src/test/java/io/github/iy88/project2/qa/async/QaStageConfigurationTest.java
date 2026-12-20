package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.QaAnswerBasisReader;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamWriter;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class QaStageConfigurationTest {
    private final QaStageConfiguration configuration = new QaStageConfiguration();
    private final PlatformTransactionManager transactionManager =
            mock(PlatformTransactionManager.class);

    @Test
    void returnsNullWhenAnyRequiredDependencyIsMissing() {
        List<Class<?>> required = List.of(
                RagPipeline.class,
                QaPorts.QaReadPort.class,
                QaPorts.DependencyAccess.class,
                QaPorts.QaMutationPort.class,
                QaGenerationRepository.class,
                QaGenerationContextRepository.class,
                QaGenerationModelStageRepository.class,
                QaModelCalls.class,
                GenerationProvider.class,
                EmbeddingService.class,
                EvidenceSearchPort.class,
                QaAnswerBasisReader.class,
                StreamWriter.class,
                StreamBatchPolicy.class,
                GenerationStreamPort.class,
                GenerationOutbox.class);

        for (Class<?> missing : required) {
            assertThat(handler(beansWithAllExcept(missing), validEnvironment()))
                    .as("missing " + missing.getSimpleName())
                    .isNull();
        }
        assertThat(handler(beansWithAllExcept(RagPipeline.class), new MockEnvironment())).isNull();
    }

    @Test
    void wiresWorkerWhenAllPortsExistAndClockIsOptional() {
        assertThat(handler(beansWithAllExcept(Object.class), validEnvironment()))
                .isInstanceOf(QaModelStageWorker.class);
        assertThat(handler(beansWithAllExcept(Clock.class), validEnvironment()))
                .isInstanceOf(QaModelStageWorker.class);
    }

    @Test
    void rejectsMissingOrInvalidBridgeConfigurationOncePortsArePresent() {
        StaticListableBeanFactory beans = beansWithAllExcept(Object.class);

        MockEnvironment missingReranker = validEnvironment();
        missingReranker.setProperty("DASHSCOPE_RERANKER_MODEL", " ");
        assertThatThrownBy(() -> handler(beans, missingReranker))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DASHSCOPE_RERANKER_MODEL");

        MockEnvironment invalidLimit = validEnvironment();
        invalidLimit.setProperty("LLM_INPUT_LIMIT_TOKENS", "0");
        assertThatThrownBy(() -> handler(beans, invalidLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LLM_INPUT_LIMIT_TOKENS");

        MockEnvironment nonNumericLimit = validEnvironment();
        nonNumericLimit.setProperty("LLM_CONTEXT_LIMIT_TOKENS", "many");
        assertThatThrownBy(() -> handler(beans, nonNumericLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LLM_CONTEXT_LIMIT_TOKENS");

        MockEnvironment missingOutputLimit = validEnvironment();
        missingOutputLimit.setProperty("LLM_MAX_OUTPUT_TOKENS", "");
        assertThatThrownBy(() -> handler(beans, missingOutputLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LLM_MAX_OUTPUT_TOKENS");
    }

    private ModelStageHandler handler(StaticListableBeanFactory beans, Environment environment) {
        return configuration.qaModelStageHandler(
                beans.getBeanProvider(RagPipeline.class),
                beans.getBeanProvider(QaPorts.QaReadPort.class),
                beans.getBeanProvider(QaPorts.DependencyAccess.class),
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(QaGenerationRepository.class),
                beans.getBeanProvider(QaGenerationContextRepository.class),
                beans.getBeanProvider(QaGenerationModelStageRepository.class),
                beans.getBeanProvider(QaModelCalls.class),
                beans.getBeanProvider(GenerationProvider.class),
                beans.getBeanProvider(EmbeddingService.class),
                beans.getBeanProvider(EvidenceSearchPort.class),
                beans.getBeanProvider(QaAnswerBasisReader.class),
                beans.getBeanProvider(StreamWriter.class),
                beans.getBeanProvider(StreamBatchPolicy.class),
                beans.getBeanProvider(GenerationStreamPort.class),
                beans.getBeanProvider(GenerationOutbox.class),
                beans.getBeanProvider(Clock.class),
                transactionManager,
                environment);
    }

    private static StaticListableBeanFactory beansWithAllExcept(Class<?> missing) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        for (Class<?> type : java.util.List.of(
                RagPipeline.class,
                QaPorts.QaReadPort.class,
                QaPorts.DependencyAccess.class,
                QaPorts.QaMutationPort.class,
                QaGenerationRepository.class,
                QaGenerationContextRepository.class,
                QaGenerationModelStageRepository.class,
                QaModelCalls.class,
                GenerationProvider.class,
                EmbeddingService.class,
                EvidenceSearchPort.class,
                QaAnswerBasisReader.class,
                StreamWriter.class,
                StreamBatchPolicy.class,
                GenerationStreamPort.class,
                GenerationOutbox.class)) {
            if (type != missing) {
                beans.addBean(type.getName(), mock(type));
            }
        }
        if (missing != Clock.class) {
            beans.addBean("clocks",
                    Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC));
        }
        return beans;
    }

    private static MockEnvironment validEnvironment() {
        return new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "qwen3.8-flash")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "rerank-test")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "32000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "24000")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "4000")
                .withProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "2562")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-test");
    }
}
