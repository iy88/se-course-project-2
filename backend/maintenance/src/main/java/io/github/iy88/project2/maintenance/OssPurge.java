package io.github.iy88.project2.maintenance;

import java.util.HashSet;
import java.util.List;

final class OssPurge {

    interface Inventory {
        Page list(String continuationToken);
        void delete(String key);
    }

    record Page(List<String> keys, String nextContinuationToken) {}

    static long run(Inventory inventory, boolean confirmed) {
        String token = null;
        var previousPage = new HashSet<String>();
        long objects = 0;
        while (true) {
            var page = inventory.list(token);
            requireCompletePage(page);
            if (confirmed && page.keys().stream().anyMatch(previousPage::contains)) {
                throw new IllegalStateException("OSS still lists a deleted entry from the previous page");
            }
            previousPage.clear();
            for (String key : page.keys()) {
                if (confirmed) {
                    deleteOnce(inventory, key, previousPage);
                }
                objects++;
            }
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

    private static void deleteOnce(Inventory inventory, String key, HashSet<String> previousPage) {
        if (!previousPage.add(key)) {
            throw new IllegalStateException("OSS listed a duplicate entry");
        }
        inventory.delete(key);
    }

    private OssPurge() {}
}
