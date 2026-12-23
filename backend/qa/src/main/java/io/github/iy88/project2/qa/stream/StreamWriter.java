package io.github.iy88.project2.qa.stream;

/** Transactional stream writer called by the generation executor for sources, deltas, and terminals. */
public interface StreamWriter {
    WriteResult sources(StreamBatchCredentials credentials, StreamEvents.Sources sources);

    WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta);

    WriteResult terminal(StreamBatchCredentials credentials, StreamEvents.Terminal terminal,
            StreamTerminalCredential finalCredential);

    record WriteResult(long firstSeq, long lastSeq, long committedBatchNo, boolean duplicate) { }
}
