package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class JpaAnswerUsageReaderTest {
    private static final UUID ANSWER = UUID.fromString("30000000-0000-4000-8000-000000000011");

    @Test
    void contextRequiresOneSuccessfulGenerationWithACompletionReceipt() {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        var sql = ArgumentCaptor.forClass(String.class);
        when(entities.createNativeQuery(sql.capture())).thenReturn(query);
        when(query.setParameter("answerVersionId", ANSWER)).thenReturn(query);
        when(query.getResultList()).thenReturn(java.util.List.<Object[]>of(
                new Object[] {ANSWER, 497L, 79L}))
                .thenReturn(java.util.List.of())
                .thenReturn(java.util.List.of(new Object[] {ANSWER, 497L, null}, new Object[] {ANSWER, 1L, 0L}));
        var reader = new JpaAnswerUsageReader(entities);
        assertThat(reader.generationReceipt(ANSWER).contextTokens("HIGH")).isEqualTo(418L);
        assertThat(reader.generationReceipt(ANSWER)).isNull();
        assertThat(reader.generationReceipt(ANSWER)).isNull();
        assertThat(sql.getValue()).contains("a.total_tokens, a.reasoning_tokens", "r.task_id = a.task_id",
                "a.purpose = 'QA_GENERATION'", "a.outcome = 'SUCCEEDED'", "a.sent_at IS NOT NULL");
    }

    @Test
    void usesReportedTotalAndOnlyDeductsReportedReasoningForAnEnabledMode() {
        var missing = new AnswerUsageReader.GenerationReceipt(ANSWER, 497L, null);
        assertThat(missing.contextTokens("OFF")).isEqualTo(497L);
        assertThat(missing.contextTokens(null)).isNull();
        assertThat(missing.contextTokens("UNKNOWN")).isNull();
        for (String level : java.util.List.of("LOW", "MEDIUM", "HIGH")) {
            assertThat(missing.contextTokens(level)).isNull();
            assertThat(new AnswerUsageReader.GenerationReceipt(ANSWER, 497L, 0L).contextTokens(level))
                    .isEqualTo(497L);
            for (long invalid : new long[] {-1L, 497L, 498L}) {
                assertThat(new AnswerUsageReader.GenerationReceipt(ANSWER, 497L, invalid).contextTokens(level))
                        .isNull();
            }
        }
        for (String level : java.util.List.of("OFF", "MEDIUM")) {
            assertThat(new AnswerUsageReader.GenerationReceipt(ANSWER, null, 0L).contextTokens(level)).isNull();
            assertThat(new AnswerUsageReader.GenerationReceipt(ANSWER, 0L, 0L).contextTokens(level)).isNull();
        }
    }

    @Test
    void aggregatesKnownGenerationCacheHitsWithAllAnswerInputs() {
        AnswerUsage usage = read(row(0, 0, 3, 3, 1500, 1, 1, 200, 1, 300, 0));

        assertThat(usage.inputTokens()).isEqualTo(1500L);
        assertThat(usage.outputTokens()).isEqualTo(200L);
        assertThat(usage.cacheHitInputTokens()).isEqualTo(300L);
        assertThat(usage.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.cacheHitInputTokens()).isLessThanOrEqualTo(usage.inputTokens());
    }

    @Test
    void reportsKnownGenerationCacheZeroDespiteInFlightAndUncertainRetrieval() {
        AnswerUsage usage = read(row(1, 0, 3, 3, 1500, 1, 1, 200, 1, 0, 0, 1, 0, 0));

        assertThat(usage.inputTokens()).isEqualTo(1500L);
        assertThat(usage.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(usage.outputTokens()).isEqualTo(200L);
        assertThat(usage.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(usage.cacheHitInputTokens()).isZero();
        assertThat(usage.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
    }

    @Test
    void reportsPartialWhenAnotherMeasuredGenerationDoesNotReportCache() {
        AnswerUsage usage = read(row(0, 0, 4, 4, 1500, 2, 2, 200, 1, 0, 0));

        assertThat(usage.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.cacheHitInputTokens()).isZero();
        assertThat(usage.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
    }

    @Test
    void reportsPartialKnownSubtotalsAndUnknownOrPendingFields() {
        AnswerUsage partial = read(row(1, 1, 2, 1, 100, 1, 1, 20, 1, 10, 0));
        assertThat(partial.inputTokens()).isEqualTo(100L);
        assertThat(partial.outputTokens()).isEqualTo(20L);
        assertThat(partial.cacheHitInputTokens()).isEqualTo(10L);
        assertThat(partial.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(partial.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(partial.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);

        AnswerUsage unknown = read(row(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0));
        assertThat(unknown.inputTokens()).isNull();
        assertThat(unknown.outputTokens()).isNull();
        assertThat(unknown.cacheHitInputTokens()).isNull();
        assertThat(unknown.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(unknown.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(unknown.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);

        AnswerUsage pending = read(row(1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        assertThat(pending.inputTokens()).isNull();
        assertThat(pending.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.PENDING);
        assertThat(pending.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.PENDING);
        assertThat(pending.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.PENDING);
    }

    @Test
    void distinguishesNoSendFromInputOnlyAttempts() {
        AnswerUsage noSend = read(row(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2));
        assertThat(noSend.inputTokens()).isNull();
        assertThat(noSend.outputTokens()).isNull();
        assertThat(noSend.cacheHitInputTokens()).isNull();
        assertThat(noSend.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(noSend.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(noSend.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);

        AnswerUsage inputOnly = read(row(0, 0, 2, 2, 50, 0, 0, 0, 0, 0, 0));
        assertThat(inputOnly.inputTokens()).isEqualTo(50L);
        assertThat(inputOnly.outputTokens()).isNull();
        assertThat(inputOnly.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(inputOnly.cacheHitInputTokens()).isNull();
        assertThat(inputOnly.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);

        AnswerUsage pendingRetrieval = read(row(1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        assertThat(pendingRetrieval.cacheHitInputTokens()).isNull();
        assertThat(pendingRetrieval.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.PENDING);

        AnswerUsage generationNoSend = read(row(0, 0, 1, 1, 25, 0, 0, 0, 0, 0, 1, 0, 1, 0));
        assertThat(generationNoSend.cacheHitInputTokens()).isNull();
        assertThat(generationNoSend.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
    }

    @Test
    void bindsAnswerVersionParameterAndFailsClosedForMissingAnswer() {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entities.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(java.util.List.<Object[]>of(row(0, 0, 1, 1, 5, 1, 1, 2, 1, 1, 0)));

        AnswerUsage usage = new JpaAnswerUsageReader(entities).read(ANSWER);
        assertThat(usage.inputTokens()).isEqualTo(5L);
        verify(query).setParameter("ids", java.util.List.of(ANSWER));

        EntityManager unused = mock(EntityManager.class);
        assertThat(new JpaAnswerUsageReader(unused).read(null))
                .isEqualTo(AnswerUsage.unknown());
        verifyNoInteractions(unused);
    }

    @Test
    void excludesAuthorizedUnsentFromMeasuredUsageAndKeepsUnknownDistinct() {
        AnswerUsage uncertainOnly = read(row(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1));
        assertThat(uncertainOnly.inputTokens()).isNull();
        assertThat(uncertainOnly.outputTokens()).isNull();
        assertThat(uncertainOnly.cacheHitInputTokens()).isNull();
        assertThat(uncertainOnly.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(uncertainOnly.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(uncertainOnly.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);

        AnswerUsage sentAndUncertain = read(row(0, 0, 1, 1, 20, 1, 1, 8, 1, 4, 0, 1, 0, 1));
        assertThat(sentAndUncertain.inputTokens()).isEqualTo(20L);
        assertThat(sentAndUncertain.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(sentAndUncertain.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(sentAndUncertain.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);

        AnswerUsage confirmedNoSend = read(row(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1));
        assertThat(confirmedNoSend.inputTokens()).isNull();
        assertThat(confirmedNoSend.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
    }

    @Test
    void aggregationUsesSentEvidenceAndScopesCacheToGeneration() {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        when(entities.createNativeQuery(sql.capture())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(java.util.List.<Object[]>of(row(0, 0, 1, 1, 5, 1, 1, 2, 1, 1, 0)));

        UUID queued = UUID.randomUUID();
        var usages = new JpaAnswerUsageReader(entities).readByAnswers(java.util.List.of(queued, ANSWER));
        assertThat(usages.get(queued)).isEqualTo(AnswerUsage.pending());
        assertThat(usages.get(ANSWER).inputTokens()).isEqualTo(5);
        verify(query).getResultList();

        assertThat(sql.getValue())
                .contains("GROUP BY answer_version_id", "answer_version_id IN (:ids)")
                .contains("sent_at IS NOT NULL")
                .contains("EMBEDDING_RECOVERY_UNKNOWN")
                .contains("MODEL_RECOVERY_UNCONFIRMED")
                .contains("outbound_state <> 'AUTHORIZED'")
                .contains("purpose IN ('QA_PLAN', 'QA_GENERATION')")
                .contains("purpose <> 'QA_TITLE'")
                .contains("AND generation_attempt AND cache_hit_input_tokens IS NOT NULL), 0)::bigint AS cache_sum")
                .contains("AND generation_attempt AND cache_hit_input_tokens IS NOT NULL) AS cache_known")
                .contains("generation_attempt AND outcome <> 'PREPARED' AND NOT sent");
    }

    private static AnswerUsage read(Object[] row) {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entities.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(java.util.List.<Object[]>of(row));
        return new JpaAnswerUsageReader(entities).read(ANSWER);
    }

    private static Object[] row(long inflightAll, long inflightGeneration, long measuredAll,
            long inputKnown, long inputSum, long measuredGeneration, long outputKnown, long outputSum,
            long cacheKnown, long cacheSum, long noSendTerminal) {
        return row(inflightAll, inflightGeneration, measuredAll, inputKnown, inputSum, measuredGeneration,
                outputKnown, outputSum, cacheKnown, cacheSum, noSendTerminal, 0, 0, 0);
    }

    private static Object[] row(long inflightAll, long inflightGeneration, long measuredAll,
            long inputKnown, long inputSum, long measuredGeneration, long outputKnown, long outputSum,
            long cacheKnown, long cacheSum, long noSendTerminal, long uncertainUnsent,
            long generationNoSendTerminal, long generationUncertainUnsent) {
        return new Object[] {inflightAll, inflightGeneration, measuredAll, inputKnown, inputSum,
                measuredGeneration, outputKnown, outputSum, cacheKnown, cacheSum, noSendTerminal, uncertainUnsent,
                generationNoSendTerminal, generationUncertainUnsent, ANSWER};
    }
}
