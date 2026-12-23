package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;

/** Model context token counting; unavailable or invalid counts fail closed at dispatch. */
public interface TokenCounter {
    record Count(long tokens, QaPorts.CountKind kind) {
        public Count {
            if (tokens < 0) {
                throw new IllegalArgumentException("Token counts must not be negative");
            }
            if (kind == null || kind == QaPorts.CountKind.UNAVAILABLE) {
                throw new IllegalArgumentException("A token count requires an exact or upper-bound kind");
            }
        }
    }

    Count countText(String text);

    Count countImage(String mediaType, byte[] contentBytes, String locator);
}
