package io.github.iy88.project2.redis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;

import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;

class RedisStringCacheTest {

    @SuppressWarnings("unchecked")
    private final RedisCommands<String, String> commands = mock(RedisCommands.class);

    private final RedisStringCache cache = new RedisStringCache(commands, "test");

    @Test
    void scopesReadWriteAndDeleteToNamespace() {
        when(commands.get("test:key")).thenReturn("value");
        when(commands.del("test:key")).thenReturn(1L);

        cache.put("key", "value", Duration.ofSeconds(5));

        assertEquals("value", cache.get("key").orElseThrow());
        assertTrue(cache.delete("key"));
        verify(commands).set(eq("test:key"), eq("value"), any(SetArgs.class));
    }

    @Test
    void rejectsInvalidNamespaceKeyAndTtlBeforeUsingRedis() {
        assertThrows(IllegalArgumentException.class, () -> new RedisStringCache(commands, "wrong:namespace"));
        assertThrows(IllegalArgumentException.class, () -> cache.get(" "));
        assertThrows(IllegalArgumentException.class, () -> cache.put("key", "value", Duration.ZERO));
        verifyNoInteractions(commands);
    }
}
