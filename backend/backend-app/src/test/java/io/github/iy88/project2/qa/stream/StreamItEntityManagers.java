package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.postgresql.AsyncOutboxEntity;
import io.github.iy88.project2.postgresql.AsyncRuntimeStateEntity;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.cfg.Configuration;
import org.postgresql.ds.PGSimpleDataSource;

/** Builds the small JPA factory used by the isolated QA role integration tests. */
public final class StreamItEntityManagers {
    private StreamItEntityManagers() {
    }

    public static EntityManagerFactory entityManagerFactory(PGSimpleDataSource source) {
        var config = new Configuration()
                .addAnnotatedClass(AsyncOutboxEntity.class)
                .addAnnotatedClass(AsyncRuntimeStateEntity.class)
                .addAnnotatedClass(StreamEventEntity.class)
                .addAnnotatedClass(StreamBatchEntity.class)
                .addAnnotatedClass(AnswerPartEntity.class)
                .addAnnotatedClass(CitationEntity.class)
                .addAnnotatedClass(PartCitationEntity.class)
                .addAnnotatedClass(AnswerBasisEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        return config.buildSessionFactory();
    }
}
