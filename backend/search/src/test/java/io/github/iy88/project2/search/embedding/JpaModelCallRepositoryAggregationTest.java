package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ModelUsagePort;

import java.time.Instant;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class JpaModelCallRepositoryAggregationTest {
    @Test
    void sentPredicateExcludesAuthorizationOnlyRecoveryRowsFromCountsAndUsage() {
        EntityManager entities = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entities.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(new Object[] {0L, 0L, 0L, 0L, 0L, 0L, null, null, null, 0L, null, 0L});
        var repository = new JpaModelCallRepository(entities);
        var filter = new ModelUsagePort.Filter(Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-08T00:00:00Z"), null, null, null, null);

        assertThat(repository.totals(filter))
                .isEqualTo(new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, null, null, null, 0, null, 0));

        var sql = ArgumentCaptor.forClass(String.class);
        verify(entities).createNativeQuery(sql.capture());
        assertThat(sql.getValue())
                .contains("sent_at IS NOT NULL")
                .doesNotContain("error_code IS DISTINCT FROM")
                .doesNotContain("FILTER (WHERE outcome <> 'PREPARED')");
    }
}
