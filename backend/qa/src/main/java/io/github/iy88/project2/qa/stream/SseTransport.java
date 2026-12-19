package io.github.iy88.project2.qa.stream;

/** Transport boundary for one SSE connection. */
public interface SseTransport {
    void send(SseFrame frame);

    void complete();

    void completeWithError(Throwable failure);
}
