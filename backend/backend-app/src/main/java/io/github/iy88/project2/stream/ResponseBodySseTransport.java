package io.github.iy88.project2.stream;

import io.github.iy88.project2.qa.stream.SseFrame;
import io.github.iy88.project2.qa.stream.SseTransport;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Writes pre-encoded SSE frames without adding application or proxy buffering. */
public final class ResponseBodySseTransport implements SseTransport {
    private final ResponseBodyEmitter emitter;

    public ResponseBodySseTransport(ResponseBodyEmitter emitter) {
        this.emitter = Objects.requireNonNull(emitter, "emitter is required");
    }

    @Override
    public void send(SseFrame frame) {
        try {
            emitter.send(frame.encode().getBytes(StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new IllegalStateException("SSE frame could not be written", failure);
        }
    }

    @Override
    public void complete() {
        try {
            emitter.complete();
        } catch (RuntimeException ignored) {
            // The client may already have closed the transport.
        }
    }

    @Override
    public void completeWithError(Throwable failure) {
        try {
            emitter.completeWithError(failure);
        } catch (RuntimeException ignored) {
            // The client may already have closed the transport.
        }
    }
}
