package io.github.iy88.project2.account.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Properties;
import org.springframework.mock.env.MockEnvironment;

public final class RuntimeTestProperties {
    private RuntimeTestProperties() { }

    public static MockEnvironment environment() {
        var environment = new MockEnvironment();
        var properties = new Properties();
        try (var input = RuntimeTestProperties.class.getResourceAsStream("/runtime-test.properties")) {
            properties.load(input);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        properties.forEach((key, value) -> environment.setProperty((String) key, (String) value));
        return environment;
    }
}
