package io.github.iy88.project2.semantic;

record Neighbor(String target, String digest, double similarity) {
    boolean valid() {
        return target != null && digest != null && Double.isFinite(similarity) && Math.abs(similarity) <= 1;
    }
}
