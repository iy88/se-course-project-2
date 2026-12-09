package io.github.iy88.project2.core.async.transaction;

import java.util.function.Supplier;

public interface TransactionRunner {

    // A successful return guarantees that this transaction has committed.
    <T> T inTransaction(Supplier<T> work);
}
