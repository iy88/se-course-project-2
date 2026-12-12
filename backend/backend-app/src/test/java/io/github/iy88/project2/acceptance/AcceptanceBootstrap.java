package io.github.iy88.project2.acceptance;

import io.github.iy88.project2.account.kernel.AccountEmail;
import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.index.IndexWorker;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;

// TODO(#78, #79): Drive this setup through the formal publication Outbox and consumers once the
// upstream course and material transaction paths are available; remove the direct worker loop.
/** Seeds only the unique acceptance prefix and drives the production index executor. */
public final class AcceptanceBootstrap implements ApplicationRunner {
    static final String STUDENT_EMAIL = "i0203.student@example.test";
    private final AcceptanceFixtureStore store;
    private final PublicationPort publications;
    private final IndexWorker worker;
    private final JdbcTemplate jdbc;
    private final AcceptanceState state;
    private final ObjectProvider<EmbeddingSettings> embeddingSettings;
    private final Path directory;
    private final AtomicBoolean started = new AtomicBoolean();

    public AcceptanceBootstrap(AcceptanceFixtureStore store, PublicationPort publications, IndexWorker worker,
            JdbcTemplate jdbc, AcceptanceState state, ObjectProvider<EmbeddingSettings> embeddingSettings,
            Path directory) {
        this.store = store;
        this.publications = publications;
        this.worker = worker;
        this.jdbc = jdbc;
        this.state = state;
        this.embeddingSettings = embeddingSettings;
        this.directory = directory;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        try {
            state.phase("SEEDING");
            try {
                store.seed(directory);
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("Could not read the extracted acceptance fixture text", failure);
            }
            createStudentAccount();
            if (embeddingSettings.getIfAvailable() == null) {
                throw new IllegalStateException("DASHSCOPE/EMBEDDING settings are not configured");
            }
            Thread.ofVirtual().name("i0203-acceptance-indexer").start(this::indexAll);
        } catch (RuntimeException failure) {
            state.failed(failure);
        }
    }

    private void createStudentAccount() {
        String normalized = AccountEmail.requireNormalized(STUDENT_EMAIL);
        UUID accountId = UUID.nameUUIDFromBytes(("i0203-search-acceptance:" + normalized)
                .getBytes(StandardCharsets.UTF_8));
        Path privateDirectory = Path.of("/private/tmp/issue81-acceptance-private");
        Path credentials = privateDirectory.resolve("student.credentials");
        try {
            Files.createDirectories(privateDirectory);
            Files.setPosixFilePermissions(privateDirectory, Set.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
            List<UUID> existingIds = jdbc.query("SELECT id FROM account WHERE email_normalized = ?",
                    (row, index) -> row.getObject("id", UUID.class), normalized);
            if (!existingIds.isEmpty() && !existingIds.getFirst().equals(accountId)) {
                throw new IllegalStateException("The acceptance email is already owned by another account");
            }
            String password = Files.exists(credentials) ? readPassword(credentials) : null;
            if (existingIds.isEmpty()) {
                password = password == null ? randomPassword() : password;
                jdbc.update("""
                        INSERT INTO account
                        (id, email_normalized, display_name, password_hash, email_verified_at, role,
                         teacher_qualification_status, account_status, credential_version, revision,
                         created_at, updated_at)
                        VALUES (?, ?, '验收学生', ?, now(), 'STUDENT', 'NONE', 'ENABLED', 1, 1, now(), now())
                        """, accountId, normalized, AccountPasswordHash.encode(password.toCharArray()));
                writePassword(credentials, normalized, password);
            } else {
                String hash = jdbc.queryForObject("SELECT password_hash FROM account WHERE id = ?",
                        String.class, accountId);
                if (password == null || !AccountPasswordHash.matches(password.toCharArray(), hash)) {
                    password = randomPassword();
                    jdbc.update("""
                            UPDATE account SET password_hash = ?, account_status = 'ENABLED',
                                email_verified_at = now(), updated_at = now(),
                                credential_version = credential_version + 1
                            WHERE id = ? AND email_normalized = ?
                            """, AccountPasswordHash.encode(password.toCharArray()), accountId, normalized);
                    writePassword(credentials, normalized, password);
                } else {
                    Files.setPosixFilePermissions(credentials, Set.of(PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE));
                }
            }
            state.credentialsPath(credentials.toString());
        } catch (Exception failure) {
            throw new IllegalStateException("Could not prepare the private acceptance account", failure);
        }
    }

    private static String readPassword(Path credentials) throws IOException {
        for (String line : Files.readAllLines(credentials, StandardCharsets.UTF_8)) {
            if (line.startsWith("password=")) {
                String value = line.substring("password=".length());
                return value.isBlank() ? null : value;
            }
        }
        return null;
    }

    private static void writePassword(Path credentials, String email, String password) throws IOException {
        var permissions = java.nio.file.attribute.PosixFilePermissions.asFileAttribute(Set.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        if (!Files.exists(credentials)) {
            Files.createFile(credentials, permissions);
        } else {
            Files.setPosixFilePermissions(credentials, Set.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE));
        }
        Files.writeString(credentials, "email=" + email + "\npassword=" + password + "\n",
                StandardCharsets.UTF_8);
    }

    private void indexAll() {
        try {
            var old = store.materialVersion(AcceptanceFixtureStore.id("version-a1"));
            state.phase("INDEXING_OLD_MATERIAL");
            publications.register(new PublicationPort.Intent(new PublicationPort.Candidate(
                    PublicationPort.Kind.MATERIAL, old.materialId(), old.versionId(), old.publicationEpoch(),
                    store.materialHash(old.versionId())), null, old.sourceRevision(),
                    old.fileSetFingerprint()));
            runUntil(List.of(new Target(PublicationPort.Kind.MATERIAL, old.materialId(), old.versionId(),
                    old.publicationEpoch())), Duration.ofMinutes(3));

            state.phase("INDEXING_CURRENT");
            List<Target> targets = new java.util.ArrayList<>();
            for (var course : store.courses(true)) {
                publications.register(new PublicationPort.Intent(new PublicationPort.Candidate(
                        PublicationPort.Kind.COURSE, course.courseId(), course.contentId(),
                        course.publicationEpoch(), store.courseDigest(course)), null, null, null));
                targets.add(new Target(PublicationPort.Kind.COURSE, course.courseId(), course.contentId(),
                        course.publicationEpoch()));
            }
            for (var material : store.activeMaterials()) {
                publications.register(new PublicationPort.Intent(new PublicationPort.Candidate(
                        PublicationPort.Kind.MATERIAL, material.materialId(), material.versionId(),
                        material.publicationEpoch(), store.materialHash(material.versionId())), null,
                        material.sourceRevision(), material.fileSetFingerprint()));
                targets.add(new Target(PublicationPort.Kind.MATERIAL, material.materialId(), material.versionId(),
                        material.publicationEpoch()));
            }
            runUntil(targets, Duration.ofMinutes(5));
            state.phase("READY");
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(AcceptanceBootstrap.class).warn("Acceptance indexing failed ({})",
                    failure.getClass().getSimpleName());
            state.failed(failure);
        }
    }

    private void runUntil(List<Target> targets, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            worker.runDue();
            if (targets.stream().allMatch(this::verified)) {
                return;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Acceptance indexing interrupted", interrupted);
            }
        }
        throw new IllegalStateException("Acceptance indexing timed out");
    }

    private boolean verified(Target target) {
        List<String> outcomes = jdbc.query("""
                SELECT outcome FROM search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                ORDER BY attempt DESC LIMIT 1
                """, (row, index) -> row.getString("outcome"), target.kind().name(), target.subjectId(),
                target.candidateId(), target.epoch());
        return !outcomes.isEmpty() && "VERIFIED".equals(outcomes.getFirst());
    }

    private static String randomPassword() {
        byte[] bytes = new byte[18];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private record Target(PublicationPort.Kind kind, UUID subjectId, UUID candidateId, long epoch) { }
}
