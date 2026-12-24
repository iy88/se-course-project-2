package io.github.iy88.project2.runtime.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.session.AccountSessionRevoker;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.core.recovery.RecoveryChange.Action;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaSessionService;
import io.github.iy88.project2.qa.QaViews;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

final class LiveDomain implements AutoCloseable {
    private static final UUID OWNER = id("owner");
    private static final UUID ACTOR = id("admin");
    private static final UUID MATERIAL = id("material");
    static final UUID VERSION = id("version");
    private static final UUID SESSION = id("session");
    private static final UUID HISTORY = id("history");
    private static final UUID MESSAGE = id("message");
    final TransactionTemplate tx;
    final QaSessionService sessions;
    final MaterialTakedowns materials;
    final AccountAdministration accounts;
    private final EntityManagerFactory emf;
    private final MaterialVersionRepository versions;
    private final AccountLifecycleRepository users;
    private final JdbcTemplate jdbc;

    LiveDomain(PGSimpleDataSource source) throws Exception {
        jdbc = new JdbcTemplate(source);
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPersistenceProvider(new HibernatePersistenceProvider());
        factory.setPackagesToScan("io.github.iy88.project2.account", "io.github.iy88.project2.qa",
                "io.github.iy88.project2.material");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none",
                "hibernate.connection.provider_disables_autocommit", "false"));
        factory.afterPropertiesSet();
        emf = factory.getObject();
        var manager = new JpaTransactionManager(emf);
        manager.setDataSource(source);
        tx = new TransactionTemplate(manager);
        EntityManager em = SharedEntityManagerCreator.createSharedEntityManager(emf);
        versions = new MaterialVersionRepository(em);
        users = new AccountLifecycleRepository(em, jdbc);
        var courses = mock(CoursePorts.class);
        when(courses.takedownImpact(MATERIAL, VERSION))
                .thenReturn(new CoursePorts.TakedownImpact(List.of(), "impact"));
        when(courses.recheckAndApplyTakedown(MATERIAL, VERSION, "impact"))
                .thenReturn(new CoursePorts.TakedownImpact(List.of(), "impact"));
        materials = new MaterialTakedowns(new MaterialRepository(em), versions, new MaterialTakedownRepository(em),
                null, null, new MaterialFileRepository(em), null, null, courses, mock(PublicationPort.class));
        var runtime = mock(RuntimeStateStore.class);
        when(runtime.current()).thenReturn(java.util.Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "ledger-it")));
        var events = new AccountIdentityEvents(em, mock(OutboxStore.class), runtime);
        accounts = construct(AccountAdministration.class, users, null, null, events, mock(AccountSessionRevoker.class), null);
        var beans = new StaticListableBeanFactory();
        var attachments = mock(QaPorts.Attachments.class);
        beans.addBean("attachments", attachments);
        beans.addBean("events", mock(QaPorts.QaEventPort.class));
        var meter = mock(QaPorts.ContextMeter.class);
        when(meter.measure(any(), any(), any(), any())).thenReturn(QaViews.ContextUsage.unavailable());
        var policy = mock(QaPorts.GenerationOptionsReader.class);
        when(policy.capabilities()).thenReturn(QaGenerationOptions.capabilities(QaGenerationOptions.Policy.dashScopeVerified()));
        var repo = construct(Class.forName("io.github.iy88.project2.qa.QaRepository"), em);
        var snapshots = construct(Class.forName("io.github.iy88.project2.qa.QaSnapshotAssembler"), repo,
                mock(QaPorts.ContentReader.class), mock(QaPorts.UsageProjection.class), meter, attachments, policy);
        sessions = construct(QaSessionService.class, repo, snapshots, beans.getBeanProvider(QaPorts.SourceAccess.class),
                beans.getBeanProvider(QaPorts.GenerationIntake.class), beans.getBeanProvider(QaPorts.QaEventPort.class),
                beans.getBeanProvider(QaPorts.Attachments.class), null);
    }

    private static <T> T construct(Class<T> type, Object... params) throws Exception {
        // These domain constructors are package-private in separate Maven modules.
        var constructor = java.util.Arrays.stream(type.getDeclaredConstructors())
                .filter(candidate -> candidate.getParameterCount() == params.length)
                .findFirst().orElseThrow();
        constructor.setAccessible(true);
        return type.cast(constructor.newInstance(params));
    }

    private static UUID id(String value) {
        return UUID.nameUUIDFromBytes(("isolated-ledger:" + value).getBytes(StandardCharsets.UTF_8));
    }

    void seed() {
        jdbc.update("""
                INSERT INTO account(id,email_normalized,display_name,password_hash,email_verified_at,
                    role,teacher_qualification_status,account_status)
                VALUES (?, 'case@example.test','Test student','not-used',now(),'STUDENT','NONE','ENABLED'),
                       (?, 'admin@example.test','Test reviewer','not-used',now(),'ADMIN','APPROVED','ENABLED')
                """, OWNER, ACTOR);
        jdbc.update("""
                INSERT INTO material(id,name,current_maintainer_id,created_by,source_revision)
                VALUES (?, 'Recovery sample',?,?,1)
                """, MATERIAL, ACTOR, ACTOR);
        jdbc.update("""
                INSERT INTO material_version(id,material_id,version_no,version_status,created_by,
                    file_set_fingerprint,index_input_digest,effective_at,submitted_at)
                VALUES (?,?,1,'AVAILABLE',?,repeat('a',64),repeat('b',64),now(),now())
                """, VERSION, MATERIAL, ACTOR);
        jdbc.update("""
                INSERT INTO material_takedown_request(id,material_id,target_version_id,requested_by,
                    takedown_status,reason,impact_fingerprint,impact_confirmed_version_id,impact_confirmed_at)
                VALUES (?,?,?,?,'OPEN','sample','impact',?,now())
                """, id("request"), MATERIAL, VERSION, ACTOR, VERSION);
        for (UUID session : List.of(SESSION, HISTORY)) {
            jdbc.update("""
                    INSERT INTO qa_session(id,owner_id,origin_type,origin_snapshot,history_revision)
                    VALUES (?,?,'DIRECT','{"type":"DIRECT","titleSnapshots":{}}'::jsonb,1)
                    """, session, OWNER);
            jdbc.update("""
                    INSERT INTO qa_question_version(id,session_id,question_id,version_no,prompt_markdown)
                    VALUES (?,?,?,1,'Isolated sample')
                    """, session.equals(HISTORY) ? MESSAGE : id("second"), session, UUID.randomUUID());
        }
    }

    List<RecoveryChange> changes() {
        Instant now = Instant.now();
        return List.of(
                new RecoveryChange(id("delete-message"), Action.DELETE_MESSAGE, OWNER, HISTORY, MESSAGE, 1, now),
                new RecoveryChange(id("delete-session"), Action.DELETE_SESSION, OWNER, SESSION, null, 1, now),
                new RecoveryChange(id("take-down"), Action.TAKE_DOWN, ACTOR, MATERIAL, VERSION, 1, now,
                        new RecoveryChange.Decision(id("request"), "ADMIN", "withdraw", "impact", null)),
                new RecoveryChange(id("disable"), Action.DISABLE, ACTOR, OWNER, null, 1, now,
                        new RecoveryChange.Decision(null, "ADMIN", "disable", null, null)));
    }

    void apply(RecoveryChange change) {
        switch (change.action()) {
            case DELETE_MESSAGE -> sessions.deleteMessage(change.actor(), change.target(), change.child(),
                    Long.toString(change.revision()));
            case DELETE_SESSION -> sessions.deleteSession(change.actor(), change.target());
            case TAKE_DOWN -> materials.restoreTakedown(change);
            case DISABLE, ENABLE -> accounts.restoreStatus(change);
        }
    }

    boolean visible() {
        return Boolean.TRUE.equals(tx.execute(status -> versions.available(MATERIAL, false)
                .filter(v -> VERSION.equals(v.id())).isPresent()));
    }

    void verify(boolean before) {
        assertThat(visible()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT takedown_status FROM material_takedown_request WHERE id=?",
                String.class, id("request"))).isEqualTo(before ? "OPEN" : "APPROVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM account_status_change", Integer.class))
                .isEqualTo(before ? 0 : 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_change_delivery", Integer.class))
                .isGreaterThan(before ? -1 : 0);
        tx.executeWithoutResult(status -> {
            assertThat(users.account(OWNER, false).orElseThrow().enabled()).isEqualTo(before);
            assertThat(sessions.listSessions(OWNER, 1, 10).total()).isEqualTo(before ? 2L : 0L);
            assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM qa_question_version WHERE id = ?",
                    Boolean.class, MESSAGE)).isEqualTo(before);
            if (before) {
                assertThat(sessions.getSession(OWNER, SESSION, null).sessionId()).isEqualTo(SESSION);
            } else {
                assertThatThrownBy(() -> sessions.getSession(OWNER, SESSION, null))
                        .isInstanceOfSatisfying(QaFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
                assertThat(sessions.getSession(OWNER, HISTORY, null).messages()).isEmpty();
            }
        });
    }

    @Override
    public void close() {
        emf.close();
    }
}
