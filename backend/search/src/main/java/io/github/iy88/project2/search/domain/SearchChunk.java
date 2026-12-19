package io.github.iy88.project2.search.domain;

/** One deterministic retrieval chunk with a source range measured in Unicode code points. */
public record SearchChunk(String chunkKey, String text, int start, int end) {
}
