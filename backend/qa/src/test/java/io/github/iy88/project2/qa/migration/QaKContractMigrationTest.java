package io.github.iy88.project2.qa.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Arrays;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

class QaKContractMigrationTest {
    @Test
    void packagedMigrationsShareOneContinuousVersionSequence() throws IOException {
        var migrations = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/V*.sql");
        var versions = Arrays.stream(migrations)
                .map(Resource::getFilename)
                .map(name -> Integer.parseInt(name.substring(1, name.indexOf("__"))))
                .sorted()
                .toList();

        assertThat(versions).as("Flyway migrations visible to QA: %s", Arrays.toString(migrations))
                .isNotEmpty()
                .containsExactlyElementsOf(IntStream.rangeClosed(1, versions.size()).boxed().toList());
    }
}
