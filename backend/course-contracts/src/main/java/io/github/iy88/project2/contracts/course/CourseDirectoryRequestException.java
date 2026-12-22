package io.github.iy88.project2.contracts.course;

/** A public course directory filter or cursor cannot be used. */
public final class CourseDirectoryRequestException extends IllegalArgumentException {
    public CourseDirectoryRequestException(String message) {
        super(message);
    }
}
