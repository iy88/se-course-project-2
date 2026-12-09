package io.github.iy88.project2.maintenance.storage;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;

public final class OssPurge {

    public interface Inventory {
        Page list(String continuationToken);
        void deleteBatch(List<String> keys);
    }

    public record Page(List<String> keys, String nextContinuationToken) {}

    public static long run(Inventory inventory, boolean confirmed) {
        String token = null;
        var previousPage = new HashSet<String>();
        long objects = 0;
        while (true) {
            var page = inventory.list(token);
            requireCompletePage(page);
            if (confirmed && !page.keys().isEmpty()) {
                if (!Collections.disjoint(previousPage, page.keys())) {
                    throw new IllegalStateException("OSS still lists a deleted entry from the previous page");
                }
                previousPage = new HashSet<>(page.keys());
                if (previousPage.size() != page.keys().size()) {
                    throw new IllegalStateException("OSS listed a duplicate entry");
                }
                inventory.deleteBatch(page.keys());
            }
            objects += page.keys().size();
            // After deleting a batch, drain the first page again rather than following an old token.
            String next = confirmed ? null : page.nextContinuationToken();
            if (confirmed ? page.keys().isEmpty() : next == null) {
                return objects;
            }
            if (next != null && next.equals(token)) {
                throw new IllegalStateException("OSS pagination did not advance");
            }
            token = next;
        }
    }

    private static void requireCompletePage(Page page) {
        if (page.nextContinuationToken() != null && page.keys().isEmpty()) {
            throw new IllegalStateException("OSS returned an empty truncated page");
        }
    }

    private OssPurge() {}
}
