package io.github.iy88.project2;

import com.zaxxer.hikari.HikariDataSource;
import io.github.iy88.project2.postgresql.VectorFixtureStore;
import io.github.iy88.project2.redis.RedisStringCache;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
class StorageConfiguration {

    @Configuration(proxyBeanMethods = false)
    @Conditional(DatabaseUrlConfigured.class)
    static class Postgresql {

        @Bean
        HikariDataSource dataSource(Environment environment) {
            var dataSource = new HikariDataSource();
            dataSource.setJdbcUrl(environment.getRequiredProperty("database.url"));
            dataSource.setUsername(environment.getRequiredProperty("project2.database.username"));
            dataSource.setPassword(environment.getProperty("project2.database.password", ""));
            return dataSource;
        }

        @Bean
        JdbcTemplate jdbcTemplate(HikariDataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        VectorFixtureStore vectorFixtureStore(JdbcTemplate jdbcTemplate) {
            return new VectorFixtureStore(jdbcTemplate);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(RedisUrlConfigured.class)
    static class Redis {

        @Bean(destroyMethod = "shutdown")
        RedisClient redisClient(Environment environment) {
            return RedisClient.create(environment.getRequiredProperty("redis.url"));
        }

        @Bean
        StatefulRedisConnection<String, String> redisConnection(RedisClient client) {
            return client.connect();
        }

        @Bean
        RedisStringCache redisCache(StatefulRedisConnection<String, String> connection, Environment environment) {
            return new RedisStringCache(connection.sync(), environment.getRequiredProperty("project2.redis.namespace"));
        }
    }

    static class DatabaseUrlConfigured implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return StringUtils.hasText(context.getEnvironment().getProperty("database.url"));
        }
    }

    static class RedisUrlConfigured implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return StringUtils.hasText(context.getEnvironment().getProperty("redis.url"));
        }
    }
}
