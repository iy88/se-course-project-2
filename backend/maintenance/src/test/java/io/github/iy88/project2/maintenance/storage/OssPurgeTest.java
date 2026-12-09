package io.github.iy88.project2.maintenance.storage;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OssPurgeTest {
    private static final String FIRST_KEY = "one";
    private static final String SECOND_KEY = "two";
    private static final String NEXT = "next-page";

    @Test
    void previewTraversesAllPagesWithoutDeleting() {
        var inventory = new FakeInventory();
        assertEquals(2L, OssPurge.run(inventory, false));
        assertEquals(List.of(FIRST_KEY, SECOND_KEY), inventory.remaining);
    }

    @Test
    void confirmedPurgeDrainsObjectsAndCanBeRerun() {
        var inventory = new FakeInventory();
        assertEquals(2L, OssPurge.run(inventory, true));
        assertEquals(List.of(), inventory.remaining);
        assertEquals(0L, OssPurge.run(inventory, true));
    }

    @Test
    void partialFailurePropagatesAndLeavesRemainingEntries() {
        var inventory = new FakeInventory();
        inventory.failOnSecondKey = true;
        assertThrows(IllegalStateException.class, () -> OssPurge.run(inventory, true));
        assertEquals(List.of(SECOND_KEY), inventory.remaining);
    }

    @Test
    void stopsWhenDeletedPageIsListedAgain() {
        var inventory = org.mockito.Mockito.mock(OssPurge.Inventory.class);
        org.mockito.Mockito.when(inventory.list(null)).thenReturn(new OssPurge.Page(List.of(FIRST_KEY), NEXT));
        assertThrows(IllegalStateException.class, () -> OssPurge.run(inventory, true));
        org.mockito.Mockito.verify(inventory).deleteBatch(List.of(FIRST_KEY));
    }

    private static final class FakeInventory implements OssPurge.Inventory {
        private final List<String> remaining = new ArrayList<>(List.of(FIRST_KEY, SECOND_KEY));
        private boolean failOnSecondKey;

        @Override
        public OssPurge.Page list(String token) {
            if (remaining.isEmpty()) {
                return new OssPurge.Page(List.of(), null);
            }
            if (remaining.size() == 2 && token == null) {
                return new OssPurge.Page(List.of(FIRST_KEY), NEXT);
            }
            return new OssPurge.Page(List.of(remaining.getLast()), null);
        }

        @Override
        public void deleteBatch(List<String> keys) {
            if (failOnSecondKey && keys.contains(SECOND_KEY)) {
                throw new IllegalStateException("AccessDenied");
            }
            remaining.removeAll(keys);
        }
    }
}
