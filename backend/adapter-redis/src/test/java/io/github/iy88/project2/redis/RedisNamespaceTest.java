package io.github.iy88.project2.redis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;

class RedisNamespaceTest {

    @SuppressWarnings("unchecked")
    private final RedisCommands<String, String> commands = mock(RedisCommands.class);

    @Test
    void clearsOnlyKeysInsideTheConfiguredNamespace() {
        var batch = new KeyScanCursor<String>();
        batch.getKeys().addAll(java.util.List.of("课笺:cache[?]*:one", "课笺:cache[?]*:two",
                "课笺:cache[?]*-other:one", "课笺:cachex:one"));
        batch.setFinished(true);
        when(commands.scan(any(ScanCursor.class), any(ScanArgs.class))).thenReturn(batch);
        when(commands.unlink("课笺:cache[?]*:one", "课笺:cache[?]*:two")).thenReturn(2L);

        assertEquals(2, new RedisNamespace(commands, "课笺:cache[?]*").clearNamespace());
        verify(commands).scan(any(ScanCursor.class), any(ScanArgs.class));
        verify(commands).unlink("课笺:cache[?]*:one", "课笺:cache[?]*:two");
    }
}
