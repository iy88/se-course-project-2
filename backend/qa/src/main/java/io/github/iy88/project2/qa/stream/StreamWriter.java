package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaViews;
import java.util.List;

/** Transactional stream writer called by the generation executor for sources, deltas, and terminals. */
public interface StreamWriter {
    WriteResult sources(StreamBatchCredentials credentials, StreamEvents.Sources sources);

    WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta);

    /**
     * Writes a delta batch with metadata for citations actually referenced by this batch. The
     * default keeps existing writers compatible; the persisted writer uses it to store only cited
     * sources and their ordered locators in the same transaction as the delta.
     */
    default WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta,
            List<QaViews.CitationView> citations) {
        return delta(credentials, delta);
    }

    WriteResult terminal(StreamBatchCredentials credentials, StreamEvents.Terminal terminal,
            StreamTerminalCredential finalCredential);

    record WriteResult(long firstSeq, long lastSeq, long committedBatchNo, boolean duplicate) { }
}
