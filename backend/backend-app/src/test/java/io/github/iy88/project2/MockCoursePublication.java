package io.github.iy88.project2;

import io.github.iy88.project2.course.CourseReceiptRecovery;
import io.github.iy88.project2.course.publication.CoursePublicationMessaging;
import io.github.iy88.project2.material.messaging.MaterialMessaging;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@MockitoBean(types = {CoursePublicationMessaging.class, CourseReceiptRecovery.class,
        MaterialMessaging.class}, enforceOverride = true)
public @interface MockCoursePublication { }
