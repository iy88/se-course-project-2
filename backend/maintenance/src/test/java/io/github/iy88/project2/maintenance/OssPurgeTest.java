package io.github.iy88.project2.maintenance;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OssPurgeTest {
    private static final OssPurge.Entry VERSION = new OssPurge.Entry("one", "v1", false);
    private static final OssPurge.Entry MARKER = new OssPurge.Entry("one", "v2", true);
    private static final OssPurge.Cursor NEXT = new OssPurge.Cursor("one", "v2");

    @Test
    void previewTraversesAllPagesWithoutDeleting() {
        var inventory = new FakeInventory();
        assertEquals(new OssPurge.Count(1, 1), OssPurge.run(inventory, false));
        assertEquals(List.of(VERSION, MARKER), inventory.remaining);
    }

    @Test
    void confirmedPurgeDrainsVersionsAndMarkersAndCanBeRerun() {
        var inventory = new FakeInventory();
        assertEquals(new OssPurge.Count(1, 1), OssPurge.run(inventory, true));
        assertEquals(List.of(), inventory.remaining);
        assertEquals(new OssPurge.Count(0, 0), OssPurge.run(inventory, true));
    }

    @Test
    void partialFailurePropagatesAndLeavesRemainingEntries() {
        var inventory = new FakeInventory();
        inventory.failOnMarker = true;
        assertThrows(IllegalStateException.class, () -> OssPurge.run(inventory, true));
        assertEquals(List.of(MARKER), inventory.remaining);
    }

    @Test
    void stopsWhenDeletedPageIsListedAgain() {
        var inventory = org.mockito.Mockito.mock(OssPurge.Inventory.class);
        org.mockito.Mockito.when(inventory.list(null)).thenReturn(new OssPurge.Page(List.of(VERSION), NEXT));
        assertThrows(IllegalStateException.class, () -> OssPurge.run(inventory, true));
        org.mockito.Mockito.verify(inventory).delete(VERSION);
    }

    private static final class FakeInventory implements OssPurge.Inventory {
        private final List<OssPurge.Entry> remaining = new ArrayList<>(List.of(VERSION, MARKER));
        private boolean failOnMarker;

        @Override
        public OssPurge.Page list(OssPurge.Cursor cursor) {
            if (remaining.isEmpty()) {
                return new OssPurge.Page(List.of(), null);
            }
            if (remaining.size() == 2 && cursor == null) {
                return new OssPurge.Page(List.of(VERSION), NEXT);
            }
            return new OssPurge.Page(List.of(remaining.getLast()), null);
        }

        @Override
        public void delete(OssPurge.Entry entry) {
            if (failOnMarker && entry.deleteMarker()) {
                throw new IllegalStateException("AccessDenied");
            }
            remaining.remove(entry);
        }
    }
}
