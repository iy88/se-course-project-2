package io.github.iy88.project2.runtime;

import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
class SchedulerRoleConfiguration {
    private static final String CHECK_INTERVAL_KEY = "SCHEDULER_LOCK_CHECK_INTERVAL_MS";
    private static final long DEFAULT_CHECK_INTERVAL_MS = 2_000L;

    @Bean(initMethod = "start", destroyMethod = "close")
    SchedulerLock schedulerLock(DataSource dataSource, Environment environment, ApplicationContext context) {
        return new SchedulerLock(dataSource, checkInterval(environment), () -> close(context));
    }

    private static long checkInterval(Environment environment) {
        String raw = environment.getProperty(CHECK_INTERVAL_KEY);
        if (raw == null) {
            return DEFAULT_CHECK_INTERVAL_MS;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(CHECK_INTERVAL_KEY + " must be an integer", failure);
        }
    }

    private static void close(ApplicationContext context) {
        if (context instanceof ConfigurableApplicationContext closeable) {
            try {
                closeable.close();
            } finally {
                // A broker client may retain non-daemon threads after losing the lock.
                System.exit(1);
            }
        }
    }
}
