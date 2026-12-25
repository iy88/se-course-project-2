package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import java.util.function.Function;

/** Re-lock and revalidate the same delivery after a failed success write, including commit failure. */
public final class GenerationTerminalTransaction {
    public static final String RECORD_FAILED = "QA_OUTPUT_RECORD_FAILED";
    private static final System.Logger LOG = System.getLogger(GenerationTerminalTransaction.class.getName());
    private final boolean failed;
    private boolean writingSuccess;

    private GenerationTerminalTransaction(boolean failed) {
        this.failed = failed;
    }

    public static <T> T run(TransactionRunner transactions, Function<GenerationTerminalTransaction, T> work) {
        var attempt = new GenerationTerminalTransaction(false);
        try {
            return transactions.inTransaction(() -> work.apply(attempt));
        } catch (RuntimeException failure) {
            if (!attempt.writingSuccess) {
                throw failure;
            }
            LOG.log(System.Logger.Level.WARNING, "QA output transaction failed ({0})",
                    failure.getClass().getSimpleName());
            return transactions.inTransaction(() -> work.apply(new GenerationTerminalTransaction(true)));
        }
    }

    public boolean failed() {
        return failed;
    }

    public void beginSuccess() {
        if (failed) {
            throw new IllegalStateException(RECORD_FAILED);
        }
        writingSuccess = true;
    }
}
