package io.github.iy88.project2.account.session;

import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

public record SessionSettings(Clock clock, Duration absolute, Duration idle, Duration renew, EntryTokenCodec entry) {
    public SessionSettings {
        if (renew.toMillis() <= 0 || renew.compareTo(idle) >= 0 || idle.compareTo(absolute) > 0) {
            throw new IllegalArgumentException("Require 0 < SESSION_RENEW_INTERVAL < SESSION_IDLE_TTL <= SESSION_ABSOLUTE_TTL");
        }
    }
}

@Configuration(proxyBeanMethods = false)
class SessionConfiguration {
    @Bean
    SessionSettings sessionSettings(@Value("${SESSION_ENTRY_SIGNING_KEY:}") String key,
            @Value("${SESSION_ABSOLUTE_TTL:P30D}") String absolute,
            @Value("${SESSION_IDLE_TTL:P7D}") String idle,
            @Value("${SESSION_RENEW_INTERVAL:PT60S}") String renew) {
        return new SessionSettings(Clock.systemUTC(), Duration.parse(absolute), Duration.parse(idle),
                Duration.parse(renew), new EntryTokenCodec(key));
    }
}
