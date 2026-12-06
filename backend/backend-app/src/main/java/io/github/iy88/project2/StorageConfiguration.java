package io.github.iy88.project2;

import com.zaxxer.hikari.HikariDataSource;
import io.github.iy88.project2.postgresql.VectorFixtureStore;
import io.github.iy88.project2.redis.RedisStringCache;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
class StorageConfiguration {

    @Bean
    @ConditionalOnProperty("database.url")
    HikariDataSource dataSource(Environment environment) {
        var dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(environment.getRequiredProperty("database.url"));
        dataSource.setUsername(environment.getRequiredProperty("project2.database.username"));
        dataSource.setPassword(environment.getProperty("project2.database.password", ""));
        return dataSource;
    }

    @Bean
    @ConditionalOnProperty("database.url")
    JdbcTemplate jdbcTemplate(HikariDataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    @ConditionalOnProperty("database.url")
    VectorFixtureStore vectorFixtureStore(JdbcTemplate jdbcTemplate) {
        return new VectorFixtureStore(jdbcTemplate);
    }

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnProperty("redis.url")
    RedisClient redisClient(Environment environment) {
        return RedisClient.create(environment.getRequiredProperty("redis.url"));
    }

    @Bean
    @ConditionalOnProperty("redis.url")
    StatefulRedisConnection<String, String> redisConnection(RedisClient client) {
        return client.connect();
    }

    @Bean
    @ConditionalOnProperty("redis.url")
    RedisStringCache redisCache(StatefulRedisConnection<String, String> connection, Environment environment) {
        return new RedisStringCache(connection.sync(), environment.getRequiredProperty("project2.redis.namespace"));
    }
}
