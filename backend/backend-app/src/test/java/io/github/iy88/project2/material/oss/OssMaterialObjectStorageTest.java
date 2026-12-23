package io.github.iy88.project2.material.oss;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.iy88.project2.material.extraction.PermanentExtractionException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class OssMaterialObjectStorageTest {
    @Test
    void downloadUsesEncodedOriginalNameAndSafeFallback() {
        assertEquals("attachment; filename=\"__ 1_.pdf\"; filename*=UTF-8''%E8%AE%B2%E4%B9%89%201%2B.pdf",
                OssMaterialObjectStorage.downloadDisposition("讲义 1+.pdf"));
        assertEquals("attachment; filename=\"a_____b.zip\"; filename*=UTF-8''a_____b.zip",
                OssMaterialObjectStorage.downloadDisposition("a\r\n\"/\\b.zip"));
    }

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
