package io.github.iy88.project2.qa.generation;

/**
 * Boundary for the RAG/model generation implementation. It runs outside any database transaction
 * and returns only a lifecycle outcome; segment/stream writes go through the stream slice.
 */
@FunctionalInterface
public interface GenerationWork {
    GenerationWorkResult execute(GenerationWorkContext context);
}
