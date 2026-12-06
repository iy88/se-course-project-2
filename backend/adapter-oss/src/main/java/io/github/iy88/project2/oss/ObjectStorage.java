package io.github.iy88.project2.oss;

import java.io.IOException;
import java.io.InputStream;

public interface ObjectStorage {
    void put(String key, byte[] content);
    void read(String key, Reader reader) throws IOException;
    void delete(String key);

    @FunctionalInterface
    interface Reader {
        void read(InputStream stream) throws IOException;
    }
}
