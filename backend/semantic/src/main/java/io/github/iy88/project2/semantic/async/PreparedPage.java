package io.github.iy88.project2.semantic.async;

@FunctionalInterface
public interface PreparedPage {
    /** Revalidates business inputs and commits this unit while the task fence is held. */
    PageResult commit();
}
