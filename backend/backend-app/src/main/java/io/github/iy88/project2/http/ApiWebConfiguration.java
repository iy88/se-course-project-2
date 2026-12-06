package io.github.iy88.project2.http;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
class ApiWebConfiguration implements WebMvcConfigurer {
    private final ApiSecurity security;

    ApiWebConfiguration(ApiSecurity security) {
        this.security = security;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(security).addPathPatterns("/api/v1/**");
    }
}
