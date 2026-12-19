package io.github.iy88.project2.search.index;

public record IndexGeneration(String generation, String model, int dimensions, String indexName,
        String status) {
    public boolean active() {
        return "ACTIVE".equals(status);
    }
}
