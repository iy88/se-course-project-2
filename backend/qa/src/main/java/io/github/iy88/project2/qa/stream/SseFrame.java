package io.github.iy88.project2.qa.stream;

/** One encoded SSE frame; connection-only frames carry no sequence id and no private payload. */
public record SseFrame(String id, String event, String data, String comment) {
    public static SseFrame snapshot(long throughSeq, String snapshotJson) {
        return new SseFrame(Long.toString(throughSeq), StreamEvents.SNAPSHOT, snapshotJson, null);
    }

    public static SseFrame event(StreamEvent event) {
        return new SseFrame(event.sseId(), event.eventType(), event.data(), null);
    }

    public static SseFrame connectionOnly(String event) {
        return new SseFrame(null, event, "{}", null);
    }

    public static SseFrame subscriptionClosed() {
        return connectionOnly(StreamEvents.SUBSCRIPTION_CLOSED);
    }

    public static SseFrame heartbeat() {
        return new SseFrame(null, null, null, "heartbeat");
    }

    public boolean carriesPrivateData() {
        return id != null && !StreamEvents.SUBSCRIPTION_CLOSED.equals(event);
    }

    public int byteSize() {
        return encode().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    public String encode() {
        if (comment != null) {
            return ":" + comment + "\n\n";
        }
        StringBuilder frame = new StringBuilder();
        if (id != null) {
            frame.append("id: ").append(id).append('\n');
        }
        if (event != null) {
            frame.append("event: ").append(event).append('\n');
        }
        String payload = data == null ? "" : data;
        for (String line : payload.split("\n", -1)) {
            frame.append("data: ").append(line).append('\n');
        }
        return frame.append('\n').toString();
    }
}
