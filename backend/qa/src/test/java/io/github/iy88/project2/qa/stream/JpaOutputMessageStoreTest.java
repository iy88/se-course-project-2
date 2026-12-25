package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JpaOutputMessageStoreTest {
    @Test
    void opensGenerationOutputMessageWithAnswerVersionIdAndAppendsBothChannels() {
        UUID answerId = UUID.randomUUID();
        List<String> statements = new ArrayList<>();
        List<Object[]> parameters = new ArrayList<>();
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            statements.add(sql);
            Object[] params = new Object[4];
            parameters.add(params);
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenAnswer(parameter -> {
                params[parameter.getArgument(0, Integer.class)] = parameter.getArgument(1);
                return query;
            });
            when(query.executeUpdate()).thenReturn(1);
            when(query.getResultList()).thenReturn(List.<Object[]>of(
                    new Object[] {answerId, "ASSISTANT", "ASSISTANT_OUTPUT", answerId}));
            return query;
        });
        JpaOutputMessageStore store = new JpaOutputMessageStore(em);

        assertThat(store.openOutputMessageInTx(answerId)).isEqualTo(answerId);
        store.appendChannelInTx(answerId, "CONTENT", "正文\r\n");
        store.appendChannelInTx(answerId, "THINKING", "思考");
        store.sealOutputMessageInTx(answerId, "COMPLETED");

        assertThat(statements).anyMatch(sql -> sql.contains("INSERT INTO public.qa_llm_message"));
        assertThat(statements).anyMatch(sql -> sql.contains("content = content || ?"));
        assertThat(statements).anyMatch(sql -> sql.contains("COALESCE(thinking, '') || ?"));
        assertThat(statements).anyMatch(sql -> sql.contains("sealed_at = clock_timestamp()"));
        assertThat(parameters).anyMatch(params -> "正文\r\n".equals(params[1]));
        assertThat(parameters).anyMatch(params -> "思考".equals(params[1]));
        assertThat(parameters).anyMatch(params -> "COMPLETED".equals(params[1]));
    }

    @Test
    void onlyFailedAnswersMayLackOutputAndCompletionRequiresSealedNonblankContent() {
        UUID id = UUID.randomUUID();
        JpaOutputMessageStore missing = storeReturningIdentityRows(List.of());
        missing.sealOutputMessageInTx(id, "FAILED");
        assertThatThrownBy(() -> missing.sealOutputMessageInTx(id, "COMPLETED"))
                .isInstanceOf(StreamException.class);
        JpaOutputMessageStore blank = storeReturningIdentityRows(List.<Object[]>of(
                new Object[] {"COMPLETED", "ASSISTANT", "ASSISTANT_OUTPUT", id, "  ", "sealed"}));
        assertThatThrownBy(() -> blank.sealOutputMessageInTx(id, "COMPLETED"))
                .isInstanceOf(StreamException.class);
        storeReturningIdentityRows(List.<Object[]>of(
                new Object[] {"COMPLETED", "ASSISTANT", "ASSISTANT_OUTPUT", id, "正文", "sealed"}))
                .sealOutputMessageInTx(id, "COMPLETED");
    }

    @Test
    void rejectsMissingIdentityRowAndSourceConflict() {
        UUID answerId = UUID.randomUUID();

        JpaOutputMessageStore missing = storeReturningIdentityRows(List.of());
        assertThatThrownBy(() -> missing.openOutputMessageInTx(answerId))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));

        JpaOutputMessageStore conflictingSource = storeReturningIdentityRows(List.<Object[]>of(
                new Object[] {answerId, "ASSISTANT", "USER_PROMPT", answerId}));
        assertThatThrownBy(() -> conflictingSource.openOutputMessageInTx(answerId))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
    }

    @Test
    void rejectsInvalidChannelsAndChangedSealedState() {
        UUID answerId = UUID.randomUUID();
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenReturn(query);
            when(query.executeUpdate()).thenReturn(0);
            when(query.getResultList()).thenReturn(sql.contains("SELECT message_status")
                    ? List.<Object[]>of(
                            new Object[] {"FAILED", "ASSISTANT", "ASSISTANT_OUTPUT", answerId})
                    : List.<Object[]>of());
            return query;
        });
        JpaOutputMessageStore store = new JpaOutputMessageStore(em);

        assertThatThrownBy(() -> store.appendChannelInTx(answerId, "CONTENT", ""))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> store.appendChannelInTx(answerId, "NOTICE", "x"))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> store.sealOutputMessageInTx(answerId, "COMPLETED"))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
    }

    private static JpaOutputMessageStore storeReturningIdentityRows(List<Object[]> rows) {
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenReturn(query);
            when(query.executeUpdate()).thenReturn(0);
            when(query.getResultList()).thenReturn(rows);
            return query;
        });
        return new JpaOutputMessageStore(em);
    }
}
