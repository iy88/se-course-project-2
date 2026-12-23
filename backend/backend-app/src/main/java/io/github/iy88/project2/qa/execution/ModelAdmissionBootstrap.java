package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Serialize first startup across replicas. No application work runs under the bootstrap lock. */
@Component
final class ModelAdmissionBootstrap implements RedisAdmissionContinuity.Bootstrap {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    ModelAdmissionBootstrap(DataSource dataSource) {
        jdbc = new JdbcTemplate(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public void initialize(RedisAdmissionContinuity.Kind kind, Consumer<Boolean> prepare) {
        // Only the first replica changes this row. Peers wait for its Redis probe to complete
        // before their beans become available. A missing row cannot authorize fresh admission.
        transaction.executeWithoutResult(status -> {
            int changed = jdbc.update("""
                    UPDATE public.model_admission_bootstrap SET initialized_at = clock_timestamp()
                     WHERE admission_kind = ? AND initialized_at IS NULL
                    """, kind.name());
            prepare.accept(changed == 1);
        });
    }
}
