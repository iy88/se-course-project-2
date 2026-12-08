package io.github.iy88.project2.http;

import io.github.iy88.project2.core.security.access.AccessLevel;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface ApiAccess {
    String IDENTITY = "project2.api.identity";

    Mode value() default Mode.SESSION;

    AccessLevel minimum() default AccessLevel.PENDING_TEACHER;

    enum Mode {
        SESSION,
        ENTRY,
        PUBLIC_READ,
        ORIGIN_ONLY
    }
}
