package io.github.iy88.project2.account;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAvatarCleanup {
    private final JdbcTemplate jdbc;
    private final ObjectProvider<AccountAvatarStorage> storage;

    AccountAvatarCleanup(JdbcTemplate jdbc, ObjectProvider<AccountAvatarStorage> storage) {
        this.jdbc = jdbc;
        this.storage = storage;
    }

    @Transactional
    public void cleanupOne() {
        var adapter = storage.getIfAvailable();
        if (adapter == null) {
            return;
        }
        var ready = jdbc.query("""
                SELECT id, object_key, attempts FROM public.account_avatar_cleanup
                WHERE available_at <= CURRENT_TIMESTAMP
                ORDER BY available_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Cleanup(row.getObject("id", UUID.class), row.getString("object_key"),
                row.getInt("attempts"))).stream().findFirst();
        ready.ifPresent(entry -> remove(adapter, entry));
    }

    private void remove(AccountAvatarStorage adapter, Cleanup entry) {
        try {
            adapter.delete(entry.objectKey());
        } catch (AccountLifecycleFailure unavailable) {
            int delayMinutes = switch (entry.attempts()) {
                case 0 -> 1;
                case 1 -> 5;
                default -> 15;
            };
            jdbc.update("""
                    UPDATE public.account_avatar_cleanup SET attempts = attempts + 1, available_at = ? WHERE id = ?
                    """, Timestamp.from(Instant.now().plusSeconds(delayMinutes * 60L)), entry.id());
            return;
        }
        jdbc.update("DELETE FROM public.account_avatar_cleanup WHERE id = ?", entry.id());
    }

    private record Cleanup(UUID id, String objectKey, int attempts) {}
}
