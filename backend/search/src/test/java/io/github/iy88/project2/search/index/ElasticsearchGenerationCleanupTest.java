package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class ElasticsearchGenerationCleanupTest {
    @Test
    void recoveryRequestedEventRunsTheRetiredGenerationCleanup() throws Exception {
        var database = mock(DataSource.class);
        var connection = mock(Connection.class);
        var query = mock(PreparedStatement.class);
        var rows = mock(ResultSet.class);
        when(database.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(query);
        when(query.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(false);
        var cleanup = new ElasticsearchGenerationCleanup(database, mock(ElasticsearchRest.class), "rag-chunks-gtest-");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(new org.springframework.mock.env.MockEnvironment()
                    .withProperty("APP_ROLE", "worker"));
            context.registerBean(ElasticsearchGenerationCleanup.class, () -> cleanup);
            context.refresh();
            context.publishEvent(new RecoveryRequested(UUID.randomUUID()));
        }
        verify(query).executeQuery();
    }

    @Test
    void cleanupFailureDoesNotEscapeTheRecoveryEvent() throws Exception {
        var database = mock(DataSource.class);
        when(database.getConnection()).thenThrow(new SQLException("database unavailable"));
        var cleanup = new ElasticsearchGenerationCleanup(database, mock(ElasticsearchRest.class), "rag-chunks-gtest-");
        assertThatCode(() -> cleanup.recoveryRequested(new RecoveryRequested(UUID.randomUUID())))
                .doesNotThrowAnyException();
    }
}
