package io.github.iy88.project2.maintenance;

import java.util.HashSet;
import java.util.List;

final class OssPurge {

    interface Inventory {
        Page list(Cursor cursor);
        void delete(Entry entry);
    }

    record Entry(String key, String version, boolean deleteMarker) {}
    record Cursor(String keyOrToken, String version) {}
    record Page(List<Entry> items, Cursor next) {}
    record Count(long objectsOrVersions, long deleteMarkers) {}

    static Count run(Inventory inventory, boolean confirmed) {
        Cursor cursor = null;
        var previousPage = new HashSet<Entry>();
        long objects = 0;
        long markers = 0;
        while (true) {
            var page = inventory.list(cursor);
            if (page.next() != null && page.items().isEmpty()) {
                throw new IllegalStateException("OSS returned an empty truncated page");
            }
            if (confirmed && page.items().stream().anyMatch(previousPage::contains)) {
                throw new IllegalStateException("OSS still lists a deleted entry from the previous page");
            }
            previousPage.clear();
            for (var entry : page.items()) {
                if (confirmed) {
                    if (!previousPage.add(entry)) {
                        throw new IllegalStateException("OSS listed a duplicate entry");
                    }
                    inventory.delete(entry);
                }
                if (entry.deleteMarker()) {
                    markers++;
                } else {
                    objects++;
                }
            }
            if (confirmed) {
                // Drain the first page until empty without depending on deleted pagination markers.
                if (page.items().isEmpty()) {
                    return new Count(objects, markers);
                }
            } else {
                var next = page.next();
                if (next == null) {
                    return new Count(objects, markers);
                }
                if (next.equals(cursor)) {
                    throw new IllegalStateException("OSS pagination did not advance");
                }
                cursor = next;
            }
        }
    }

    private OssPurge() {}
}
