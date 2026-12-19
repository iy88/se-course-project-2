package io.github.iy88.project2.material.oss;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.iy88.project2.material.extraction.PermanentExtractionException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class OssMaterialObjectStorageTest {
    @Test
    void readsTheWholeOriginalAndRejectsBothShortAndTrailingContent() throws IOException {
        byte[] data = {1, 2, 3};
        assertArrayEquals(data, OssMaterialObjectStorage.readOriginal(new ByteArrayInputStream(data), 3));
        assertThrows(PermanentExtractionException.class,
                () -> OssMaterialObjectStorage.readOriginal(new ByteArrayInputStream(data), 4));
        assertThrows(PermanentExtractionException.class,
                () -> OssMaterialObjectStorage.readOriginal(new ByteArrayInputStream(data), 2));
    }
}
