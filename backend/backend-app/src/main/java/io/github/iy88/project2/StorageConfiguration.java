package io.github.iy88.project2;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.iy88.project2.postgresql.VectorFixtureStore;
import io.github.iy88.project2.redis.RedisStringCache;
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
    private final String redisNamespace;

    StorageConfiguration(Environment environment) {
        databaseUrl = requireText(environment, "DATABASE_URL");
        databaseUsername = requireText(environment, "DATABASE_USERNAME");
        databasePassword = requireText(environment, "DATABASE_PASSWORD");
        redisUrl = requireText(environment, "REDIS_URL");
        redisNamespace = environment.getRequiredProperty("REDIS_NAMESPACE");
    }

    @Bean
    HikariDataSource dataSource() {
        var config = new HikariConfig();
        config.setJdbcUrl(databaseUrl);
        config.setUsername(databaseUsername);
        config.setPassword(databasePassword);
        return new HikariDataSource(config);
    }

    @Bean
    JdbcTemplate jdbcTemplate(HikariDataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    VectorFixtureStore vectorFixtureStore(JdbcTemplate jdbcTemplate) {
        return new VectorFixtureStore(jdbcTemplate);
    }

    @Bean(destroyMethod = "shutdown")
    RedisClient redisClient() {
        return RedisClient.create(redisUrl);
    }

    @Bean
    StatefulRedisConnection<String, String> redisConnection(RedisClient client) {
        return client.connect();
    }

    @Bean
    RedisStringCache redisCache(StatefulRedisConnection<String, String> connection) {
        return new RedisStringCache(connection.sync(), redisNamespace);
    }

    private static String requireText(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }
}
