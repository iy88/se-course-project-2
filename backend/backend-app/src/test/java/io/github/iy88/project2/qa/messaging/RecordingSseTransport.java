package io.github.iy88.project2.qa.messaging;

import io.github.iy88.project2.qa.stream.SseFrame;
import io.github.iy88.project2.qa.stream.SseTransport;
import java.util.ArrayList;
import java.util.List;

final class RecordingSseTransport implements SseTransport {
    private final List<SseFrame> frames =
            java.util.Collections.synchronizedList(new ArrayList<>());

    @Override
    public void send(SseFrame frame) {
        frames.add(frame);
    }

    @Override
    public void complete() { }

    @Override
    public void completeWithError(Throwable failure) {
        throw new AssertionError(failure);
    }

    List<SseFrame> frames() {
        synchronized (frames) {
            return List.copyOf(frames);
        }
    }
}
