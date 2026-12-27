package io.github.iy88.project2.qa.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.model.AnswerUsage;
import io.github.iy88.project2.model.AnswerUsageReader;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.rag.PathContextReader;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;

class QaProjectionConfigurationTest {
    private static final UUID ANSWER = UUID.fromString("30000000-0000-4000-8000-000000000041");
    private static final UUID SESSION = UUID.fromString("30000000-0000-4000-8000-000000000042");
    private final EntityManager entities = mock(EntityManager.class);
    private final AnswerUsageReader receipts = mock(AnswerUsageReader.class);
    private final QaProjectionConfiguration configuration = new QaProjectionConfiguration();

    @Test
    void wiresUsageProjectionThroughModelReader() {
        AnswerUsageReader reader = answerId -> new AnswerUsage(10L, 2L, 1L,
                AnswerUsage.FieldStatus.KNOWN, AnswerUsage.FieldStatus.KNOWN,
                AnswerUsage.FieldStatus.KNOWN);

        QaPorts.UsageProjection projection = configuration.qaUsageProjection(provider(reader));

        QaViews.QueryTokenUsage usage = projection.readAnswerUsage(ANSWER);
        assertThat(usage.inputTokens()).isEqualTo(10L);
        assertThat(usage.outputTokens()).isEqualTo(2L);
        assertThat(usage.cacheHitInputTokens()).isEqualTo(1L);
        assertThat(usage.inputStatus()).isEqualTo("KNOWN");
        assertThat(configuration.answerUsageReader(mock(EntityManager.class))).isNotNull();
    }

    @Test
    void wiresPathContextMeterWhenLimitsAndPathPortExist() {
        Environment environment = environment("4100", "4000", "100");
        PathContextReader reader = (sessionId, orderedPath) -> new QaPorts.FrozenPath(
                UUID.randomUUID(), new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null,
                        null, new QaViews.TitleSnapshots("course", null, null)),
                1L, List.of(new QaPorts.FrozenMessage("USER", UUID.randomUUID(), "hi", List.of())),
                Set.of(), orderedPath, false, false);

        QaPorts.ContextMeter meter = configuration.qaContextMeter(environment, provider(reader), receipts, entities);
        QaViews.ContextUsage usage = meter.preflight(SESSION, List.of(), "q", List.of()).usage();

        assertThat(usage.countKind()).isEqualTo("UPPER_BOUND");
        assertThat(usage.usedInputTokens()).isPositive();
        assertThat(usage.contextLimitTokens()).isEqualTo(4100L);
        assertThat(usage.effectiveInputLimitTokens()).isEqualTo(4000L);
        assertThat(usage.maxOutputTokens()).isEqualTo(100L);
        assertThat(usage.usedInputTokens()).isLessThan(4000L);
        assertThat(usage.remainingInputTokens()).isEqualTo(4000L - usage.usedInputTokens());
        when(environment.getProperty("LLM_THINKING_INPUT_LIMIT_TOKENS")).thenReturn("800");
        var dual = configuration.qaContextMeter(environment, provider(reader), receipts, entities)
                .preflight(SESSION, List.of(), "q", List.of()).usage();
        assertThat(dual.effectiveInputLimitTokens()).isEqualTo(800L);
        assertThat(dual.nonThinkingInputLimitTokens()).isEqualTo(4000L);
        assertThat(dual.usedInputTokens()).isEqualTo(usage.usedInputTokens());

        var exhausted = meter.preflight(SESSION, List.of(), "q".repeat(5000), List.of()).usage();
        assertThat(exhausted.usedInputTokens()).isGreaterThan(exhausted.effectiveInputLimitTokens());
        assertThat(exhausted.remainingInputTokens()).isZero();
    }

    @Test
    void rejectsInvalidConfigurationAndKeepsMissingEvidenceUnavailable() {
        PathContextReader reader = (sessionId, orderedPath) -> new QaPorts.FrozenPath(
                UUID.randomUUID(), new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null,
                        null, null), 1L, List.of(new QaPorts.FrozenMessage("USER",
                        UUID.randomUUID(), "hi", List.of())), Set.of(), orderedPath, false, false);

        QaPorts.ContextMeter missingPath = configuration.qaContextMeter(
                environment("1000", "900", "100"), provider(null), receipts, entities);
        assertUnavailable(missingPath.measure(SESSION, List.of(), null, List.of()));

        assertThatThrownBy(() -> configuration.qaContextMeter(
                mock(Environment.class), provider(reader), receipts, entities))
                .hasMessageContaining("LLM_CONTEXT_LIMIT_TOKENS");
        assertThatThrownBy(() -> configuration.qaContextMeter(
                environment("100", "90", "200"), provider(reader), receipts, entities))
                .isInstanceOf(IllegalArgumentException.class);

        QaPorts.ContextMeter withAttachments = configuration.qaContextMeter(
                environment("1000", "900", "100"), provider(reader), receipts, entities);
        assertUnavailable(withAttachments.measure(SESSION, List.of(), null,
                List.of(UUID.randomUUID())));
    }

    @Test
    void readsOnlySelectedCompletedAnswerAndNeverFallsBackToEstimates() {
        when(receipts.generationReceipt(ANSWER)).thenReturn(
                new AnswerUsageReader.GenerationReceipt(ANSWER, 423L, 63L));
        var query = mock(jakarta.persistence.Query.class);
        when(entities.createNativeQuery(org.mockito.ArgumentMatchers.anyString())).thenReturn(query);
        when(query.setParameter("call", ANSWER)).thenReturn(query);
        when(query.setParameter("answer", ANSWER)).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of("MEDIUM"));
        var meter = configuration.qaContextMeter(environment("4100", "4000", "100"),
                provider(null), receipts, entities);
        var branch = List.of(QaPorts.MessageRef.user(UUID.randomUUID()), QaPorts.MessageRef.assistant(ANSWER));
        var measured = meter.measure(SESSION, branch, null, List.of());
        assertThat(measured.countKind()).isEqualTo("EXACT");
        assertThat(measured.usedInputTokens()).isEqualTo(360L);
        assertThat(measured.remainingInputTokens()).isEqualTo(3640L);
        when(query.getResultList()).thenReturn(List.of("OFF"));
        assertThat(meter.measure(SESSION, branch, null, List.of()).usedInputTokens()).isEqualTo(423L);
        when(query.getResultList()).thenReturn(List.of("HIGH"));
        when(receipts.generationReceipt(ANSWER)).thenReturn(
                new AnswerUsageReader.GenerationReceipt(ANSWER, 423L, null));
        assertUnavailable(meter.measure(SESSION, branch, null, List.of()));
        assertUnavailable(meter.measure(SESSION, branch, "pending", List.of()));
        assertUnavailable(meter.measure(SESSION, branch.subList(0, 1), null, List.of()));
        UUID missing = UUID.randomUUID();
        when(receipts.generationReceipt(missing)).thenReturn(null);
        assertUnavailable(meter.measure(SESSION, List.of(QaPorts.MessageRef.assistant(missing)),
                null, List.of()));
    }

    private static void assertUnavailable(QaViews.ContextUsage usage) {
        assertThat(usage.countKind()).isEqualTo("UNAVAILABLE");
        assertThat(usage.usedInputTokens()).isNull();
    }

    private static Environment environment(String context, String input, String output) {
        Environment environment = mock(Environment.class);
        when(environment.getProperty("LLM_CONTEXT_LIMIT_TOKENS")).thenReturn(context);
        when(environment.getProperty("LLM_INPUT_LIMIT_TOKENS")).thenReturn(input);
        when(environment.getProperty("LLM_MAX_OUTPUT_TOKENS")).thenReturn(output);
        when(environment.getProperty("LLM_THINKING_INPUT_LIMIT_TOKENS")).thenReturn(input);
        return environment;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
