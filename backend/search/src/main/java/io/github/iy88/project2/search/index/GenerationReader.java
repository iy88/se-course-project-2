package io.github.iy88.project2.search.index;

import java.util.Optional;

public interface GenerationReader {
    Optional<IndexGeneration> active();
}
