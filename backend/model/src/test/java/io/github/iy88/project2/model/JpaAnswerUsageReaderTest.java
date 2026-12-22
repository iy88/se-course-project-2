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
import org.mockito.ArgumentCaptor;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JpaAnswerUsageReaderTest {
    private static final UUID ANSWER = UUID.fromString("30000000-0000-4000-8000-000000000011");

    @Test
    void aggregatesKnownAttemptsWithCacheHitIncludedInInput() {
        AnswerUsage usage = read(row(0, 0, 3, 3, 1500, 1, 1, 200, 3, 300, 0));

        assertThat(usage.inputTokens()).isEqualTo(1500L);
        assertThat(usage.outputTokens()).isEqualTo(200L);
        assertThat(usage.cacheHitInputTokens()).isEqualTo(300L);
        assertThat(usage.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(usage.cacheHitInputTokens()).isLessThanOrEqualTo(usage.inputTokens());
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
    void reportsKnownZeroOnlyWhenNoProviderCallOccurred() {
        AnswerUsage noSend = read(row(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2));
        assertThat(noSend.inputTokens()).isZero();
        assertThat(noSend.outputTokens()).isZero();
        assertThat(noSend.cacheHitInputTokens()).isZero();
        assertThat(noSend.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(noSend.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(noSend.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);

        AnswerUsage inputOnly = read(row(0, 0, 2, 2, 50, 0, 0, 0, 2, 0, 0));
        assertThat(inputOnly.inputTokens()).isEqualTo(50L);
        assertThat(inputOnly.outputTokens()).isZero();
        assertThat(inputOnly.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
        assertThat(inputOnly.cacheHitInputTokens()).isZero();
        assertThat(inputOnly.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
    }

    @Test
    void bindsAnswerVersionParameterAndFailsClosedForMissingAnswer() {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entities.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(row(0, 0, 1, 1, 5, 1, 1, 2, 1, 1, 0));

        AnswerUsage usage = new JpaAnswerUsageReader(entities).read(ANSWER);
        assertThat(usage.inputTokens()).isEqualTo(5L);
        verify(query).setParameter("answerVersionId", ANSWER);

        EntityManager unused = mock(EntityManager.class);
        assertThat(new JpaAnswerUsageReader(unused).read(null))
                .isEqualTo(AnswerUsage.unknown());
        verifyNoInteractions(unused);
    }

    @Test
    void excludesAuthorizedUnsentFromMeasuredUsageAndKeepsUnknownDistinct() {
        AnswerUsage uncertainOnly = read(row(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1));
        assertThat(uncertainOnly.inputTokens()).isNull();
        assertThat(uncertainOnly.outputTokens()).isNull();
        assertThat(uncertainOnly.cacheHitInputTokens()).isNull();
        assertThat(uncertainOnly.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(uncertainOnly.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);
        assertThat(uncertainOnly.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.UNKNOWN);

        AnswerUsage sentAndUncertain = read(row(0, 0, 1, 1, 20, 1, 1, 8, 1, 4, 0, 1));
        assertThat(sentAndUncertain.inputTokens()).isEqualTo(20L);
        assertThat(sentAndUncertain.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(sentAndUncertain.outputStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);
        assertThat(sentAndUncertain.cacheHitStatus()).isEqualTo(AnswerUsage.FieldStatus.PARTIAL);

        AnswerUsage confirmedNoSend = read(row(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0));
        assertThat(confirmedNoSend.inputTokens()).isZero();
        assertThat(confirmedNoSend.inputStatus()).isEqualTo(AnswerUsage.FieldStatus.KNOWN);
    }

    @Test
    void aggregationUsesSentEvidenceAndExcludesUnconfirmedRecovery() {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        when(entities.createNativeQuery(sql.capture())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(row(0, 0, 1, 1, 5, 1, 1, 2, 1, 1, 0, 0));

        new JpaAnswerUsageReader(entities).read(ANSWER);

        assertThat(sql.getValue())
                .contains("sent_at IS NOT NULL")
                .contains("EMBEDDING_RECOVERY_UNKNOWN")
                .contains("MODEL_RECOVERY_UNCONFIRMED")
                .contains("outbound_state <> 'AUTHORIZED'");
    }

    private static AnswerUsage read(Object[] row) {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entities.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(row);
        return new JpaAnswerUsageReader(entities).read(ANSWER);
    }

    private static Object[] row(long inflightAll, long inflightOutput, long measuredAll,
            long inputKnown, long inputSum, long outputMeasured, long outputKnown, long outputSum,
            long cacheKnown, long cacheSum, long noSendTerminal) {
        return row(inflightAll, inflightOutput, measuredAll, inputKnown, inputSum, outputMeasured,
                outputKnown, outputSum, cacheKnown, cacheSum, noSendTerminal, 0);
    }

    private static Object[] row(long inflightAll, long inflightOutput, long measuredAll,
            long inputKnown, long inputSum, long outputMeasured, long outputKnown, long outputSum,
            long cacheKnown, long cacheSum, long noSendTerminal, long uncertainUnsent) {
        return new Object[] {inflightAll, inflightOutput, measuredAll, inputKnown, inputSum,
                outputMeasured, outputKnown, outputSum, cacheKnown, cacheSum, noSendTerminal, uncertainUnsent};
    }
}
