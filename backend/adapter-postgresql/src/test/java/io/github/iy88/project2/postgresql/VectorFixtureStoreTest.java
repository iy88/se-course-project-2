package io.github.iy88.project2.postgresql;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class VectorFixtureStoreTest {

    @Test
    void reportsWhetherTheInsertCreatedARow() {
        var jdbc = mock(JdbcTemplate.class);
        var store = new VectorFixtureStore(jdbc);
        var id = UUID.randomUUID();
        var vector = List.of(1f, 0f, -2f);
        when(jdbc.update(anyString(), eq(id), eq("[1.0,0.0,-2.0]"))).thenReturn(1, 0);

        assertTrue(store.insertIfAbsent(id, vector));
        assertFalse(store.insertIfAbsent(id, vector));
    }

    @Test
    void rejectsMalformedVectorsBeforeAccessingPostgres() {
        var jdbc = mock(JdbcTemplate.class);
        var store = new VectorFixtureStore(jdbc);
        var id = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class, () -> store.insertIfAbsent(id, List.of(1f, 0f)));
        assertThrows(IllegalArgumentException.class, () -> store.distance(id, List.of(1f, Float.NaN, 0f)));
        verifyNoInteractions(jdbc);
    }
}
