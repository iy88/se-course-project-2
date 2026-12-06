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

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;

class RedisStringCacheTest {

    @SuppressWarnings("unchecked")
    private final RedisCommands<String, String> commands = mock(RedisCommands.class);

    private final RedisStringCache cache = new RedisStringCache(commands, "课笺:cache");

    @Test
    void scopesReadWriteAndDeleteToNamespace() {
        when(commands.get("课笺:cache:key")).thenReturn("value");
        when(commands.del("课笺:cache:key")).thenReturn(1L);

        cache.put("key", "value", Duration.ofSeconds(5));

        assertEquals("value", cache.get("key").orElseThrow());
        assertTrue(cache.delete("key"));
        verify(commands).set(eq("课笺:cache:key"), eq("value"), any(SetArgs.class));
    }

    @Test
    void rejectsInvalidKeyAndTtlBeforeUsingRedis() {
        assertThrows(IllegalArgumentException.class, () -> cache.get(" "));
        assertThrows(IllegalArgumentException.class, () -> cache.put("key", "value", Duration.ZERO));
        verifyNoInteractions(commands);
    }

    @Test
    void clearsOnlyKeysInsideTheConfiguredNamespace() {
        var batch = new KeyScanCursor<String>();
        batch.getKeys().addAll(java.util.List.of("课笺:cache[?]*:one", "课笺:cache[?]*:two",
                "课笺:cache[?]*-other:one", "课笺:cachex:one"));
        batch.setFinished(true);
        when(commands.scan(any(ScanCursor.class), any(ScanArgs.class))).thenReturn(batch);
        when(commands.unlink("课笺:cache[?]*:one", "课笺:cache[?]*:two")).thenReturn(2L);

        assertEquals(2, new RedisStringCache(commands, "课笺:cache[?]*").clearNamespace());
        verify(commands).scan(any(ScanCursor.class), any(ScanArgs.class));
        verify(commands).unlink("课笺:cache[?]*:one", "课笺:cache[?]*:two");
    }
}
