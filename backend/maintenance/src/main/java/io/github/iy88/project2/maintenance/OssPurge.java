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
        var visited = new HashSet<Cursor>();
        var deleted = new HashSet<Entry>();
        long objects = 0;
        long markers = 0;
        while (true) {
            var page = inventory.list(cursor);
            if (page.next() != null && page.items().isEmpty()) {
                throw new IllegalStateException("OSS returned an empty truncated page");
            }
            for (var entry : page.items()) {
                if (confirmed) {
                    if (!deleted.add(entry)) {
                        throw new IllegalStateException("OSS still lists a deleted entry");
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
                cursor = page.next();
                if (cursor == null) {
                    return new Count(objects, markers);
                }
                if (!visited.add(cursor)) {
                    throw new IllegalStateException("OSS pagination did not advance");
                }
            }
        }
    }

    private OssPurge() {}
}
