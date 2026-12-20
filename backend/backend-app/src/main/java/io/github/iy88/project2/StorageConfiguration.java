package io.github.iy88.project2;

import io.github.iy88.project2.runtime.DatabasePoolSettings;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
class StorageConfiguration {

    private final String databaseUrl;
    private final String databaseUsername;
    private final String databasePassword;
    private final String redisUrl;
    private final DatabasePoolSettings poolSettings;

    StorageConfiguration(Environment environment) {
        databaseUrl = requireText(environment, "DATABASE_URL");
        databaseUsername = requireText(environment, "DATABASE_USERNAME");
        databasePassword = requireText(environment, "DATABASE_PASSWORD");
        redisUrl = requireText(environment, "REDIS_URL");
        requireText(environment, "REDIS_NAMESPACE");
        poolSettings = DatabasePoolSettings.from(environment);
    }

    @Bean
    HikariDataSource dataSource() {
        return new HikariDataSource(hikariConfig());
    }

    HikariConfig hikariConfig() {
        var config = new HikariConfig();
        config.setJdbcUrl(databaseUrl);
        config.setUsername(databaseUsername);
        config.setPassword(databasePassword);
        config.setMaximumPoolSize(poolSettings.maxSize());
        config.setMinimumIdle(poolSettings.minIdle());
        config.setConnectionTimeout(poolSettings.connectionTimeoutMs());
        config.setMaxLifetime(poolSettings.maxLifetimeMs());
        config.setLeakDetectionThreshold(poolSettings.leakDetectionThresholdMs());
        return config;
    }

    @Bean
    JdbcTemplate jdbcTemplate(HikariDataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean(destroyMethod = "shutdown")
    RedisClient redisClient() {
        return RedisClient.create(redisUrl);
    }

    @Bean
    StatefulRedisConnection<String, String> redisConnection(RedisClient client) {
        return client.connect();
    }

    private static String requireText(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }
}
