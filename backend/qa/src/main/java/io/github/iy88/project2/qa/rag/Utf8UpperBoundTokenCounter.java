package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import java.nio.charset.StandardCharsets;

/**
 * Conservative UTF-8 byte upper bound for text and a configured per-image upper bound. The image
 * bound must be validated for the selected multimodal model before this counter is used.
 */
public final class Utf8UpperBoundTokenCounter implements TokenCounter {
    private final long imageTokenUpperBound;

    public Utf8UpperBoundTokenCounter(long imageTokenUpperBound) {
        if (imageTokenUpperBound < 1) {
            throw new IllegalArgumentException("An image token upper bound must be positive");
        }
        this.imageTokenUpperBound = imageTokenUpperBound;
    }

    @Override
    public Count countText(String text) {
        if (text == null) {
            throw new IllegalArgumentException("Text is required for token counting");
        }
        return new Count(text.getBytes(StandardCharsets.UTF_8).length, QaPorts.CountKind.UPPER_BOUND);
    }

    @Override
    public Count countImage(String mediaType, byte[] contentBytes, String locator) {
        if (mediaType == null || contentBytes == null || contentBytes.length == 0) {
            throw new IllegalArgumentException("Image metadata is required for token counting");
        }
        if (imageTokenUpperBound == Long.MAX_VALUE) {
            throw new IllegalStateException("Image token bound is unavailable");
        }
        return new Count(imageTokenUpperBound, QaPorts.CountKind.UPPER_BOUND);
    }
}
