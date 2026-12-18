package io.github.iy88.project2.course.oss;

import io.github.iy88.project2.course.CourseCoverStorage;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class CourseCoverConfiguration {
    @Bean(destroyMethod = "close")
    CourseCoverStorage courseCoverStorage(Environment environment) {
        return new OssCourseCoverStorage(environment);
    }
}
