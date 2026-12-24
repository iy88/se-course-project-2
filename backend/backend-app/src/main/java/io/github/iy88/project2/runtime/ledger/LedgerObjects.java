package io.github.iy88.project2.runtime.ledger;

import java.util.List;

interface LedgerObjects {
    void create(String key, byte[] data);
    byte[] read(String key);
    List<String> keys(String prefix, int limit);
}
