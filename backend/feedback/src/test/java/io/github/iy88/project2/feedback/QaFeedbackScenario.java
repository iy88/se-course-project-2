package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import jakarta.persistence.EntityManager;

import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** Test-only QA owner using the same PostgreSQL transaction and a separate session row. */
final class QaFeedbackScenario implements QaFeedbackEvidence {
    private final UUID question = UUID.randomUUID();
    private final UUID answer = UUID.randomUUID();
    private final UUID citation = UUID.randomUUID();
    private final UUID material = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final UUID file = UUID.randomUUID();
    private final UUID session = UUID.randomUUID();
    private final CountDownLatch locked = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final JdbcTemplate jdbc;
    private final EntityManager entities;
    private final QaEvidenceScope access;
    private int reads;

    QaFeedbackScenario(JdbcTemplate jdbc, EntityManager entities, QaEvidenceScope access) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.access = access;
        UUID owner = UUID.randomUUID();
        jdbc.update("INSERT INTO public.material (id, name, current_maintainer_id, created_by) "
                + "VALUES (?, '示例资料', ?, ?)", material, owner, owner);
        jdbc.update("INSERT INTO public.material_version (id, material_id, version_no, version_status, "
                + "created_by) VALUES (?, ?, 1, 'EDITING', ?)", version, material, owner);
        jdbc.update("INSERT INTO public.material_file (id, version_id, upload_id, file_name, media_type, "
                + "size_bytes, upload_status, extraction_status) VALUES (?, ?, ?, '示例.pdf', "
                + "'application/pdf', 0, 'CONFIRMED', 'READY')", file, version, UUID.randomUUID());
        jdbc.update("INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot) "
                + "VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb))", session, owner);
        jdbc.update("INSERT INTO public.qa_question_version (id, session_id, question_id, version_no, "
                + "prompt_markdown) VALUES (?, ?, ?, 1, '示例问题')", question, session, question);
        jdbc.update("INSERT INTO public.qa_answer_version (id, session_id, question_version_id, "
                + "version_no, state, ended_at) VALUES (?, ?, ?, 1, 'COMPLETED', clock_timestamp())",
                answer, session, question);
        jdbc.update("INSERT INTO public.qa_citation (citation_id, answer_version_id, material_id, "
                + "material_version_id, material_file_id, title_snapshot, file_name_snapshot, "
                + "course_title_snapshot, locator_snapshot, ordinal) VALUES (?, ?, ?, ?, ?, "
                + "'示例资料', '示例.pdf', '示例课程', '[]'::jsonb, 0)",
                citation, answer, material, version, file);
    }

    @Override
    public EvidenceBinding bindInTx(UUID feedbackId, UUID actorId, String targetType, UUID targetId) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entities.createNativeQuery(
                "SELECT deleted_at, archived_at FROM public.qa_session WHERE id = ? FOR UPDATE")
                .setParameter(1, session).getResultList();
        if (rows.isEmpty()) {
            throw new FeedbackFailure(404, "FB-4404", "反馈目标不存在或不可见。");
        }
        Object[] state = rows.getFirst();
        if (state[0] != null) {
            throw new FeedbackFailure(409, "FB-4412", "会话已删除。");
        }
        if (state[1] != null) {
            throw new FeedbackFailure(409, "SESSION_ARCHIVED", "会话已归档。");
        }
        if (targetId.equals(citation)) {
            locked.countDown();
            try {
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        }
        if (!"answer".equals(targetType) && !"citation".equals(targetType)) {
            throw FeedbackFailure.input("targetType");
        }
        if ("answer".equals(targetType) && !targetId.equals(answer)) {
            throw new FeedbackFailure(404, "FB-4404", "反馈目标不存在或不可见。");
        }
        if ("citation".equals(targetType) && !targetId.equals(citation)) {
            throw new FeedbackFailure(404, "FB-4404", "反馈目标不存在或不可见。");
        }
        entities.createNativeQuery("INSERT INTO public.qa_feedback_evidence (feedback_id, session_id, "
                + "question_version_id, answer_version_id, citation_ids) "
                + "VALUES (?, ?, ?, ?, CAST(? AS jsonb))")
                .setParameter(1, feedbackId).setParameter(2, session).setParameter(3, question)
                .setParameter(4, answer).setParameter(5, "[\"" + citation + "\"]")
                .executeUpdate();
        return new EvidenceBinding(targetId.toString(), question, answer, Set.of(citation), Set.of(material));
    }

    @Override
    public FeedbackViews.FeedbackQuestion ownerContext(UUID feedbackId, UUID ownerId, UUID questionVersionId,
            UUID answerVersionId, List<UUID> citationIds, List<UUID> materialIds) {
        return null;
    }

    @Override
    public ReadOnlyEvidence readFeedbackEvidence(UUID feedbackId, UUID viewer) {
        assertThat(access.canReadEvidence(feedbackId, viewer)).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM public.qa_feedback_evidence WHERE feedback_id = ?", Integer.class,
                feedbackId)).isOne();
        reads++;
        var part = new Part("p", "MATERIAL", "示例回答", List.of(citation));
        var source = new Citation(citation, material, version, file, "示例资料", List.of(new Locator("p1", 1, 4)), 1);
        return new ReadOnlyEvidence(feedbackId, question, "示例问题", answer, List.of(part), List.of(source));
    }

    void exercise(ApplicationContext context, UUID student, UUID admin) throws Exception {
        var submissions = context.getBean(FeedbackSubmissions.class);
        var handling = context.getBean(FeedbackHandling.class);
        var queries = context.getBean(FeedbackQueries.class);
        var registration = context.getBean(NotificationRegistration.class);
        var administrators = context.getBean(ActiveAdministratorReader.class);
        reset(registration);
        var request = new FeedbackCommands.SubmitFeedback("answer", answer, "answer_error", "答案错误", null, null, List.of());
        var receipt = submissions.submit(student, AccessLevel.STUDENT, "answer", request);
        verifyNoInteractions(registration);
        UUID id = receipt.feedbackId();
        // Seeded, unresolved QA feedback may omit the optional conclusion flag.
        jdbc.update("UPDATE public.feedback SET conclusion_need_revision = NULL WHERE feedback_id = ?", id);
        assertThat(queries.mine(student, FeedbackStage.PENDING, 1, 20).items())
                .extracting(FeedbackViews.FeedbackListItem::feedbackId).contains(id);
        assertThat(queries.inbox(admin, AccessLevel.ADMIN, FeedbackStage.PENDING, 1, 20).items())
                .extracting(FeedbackViews.FeedbackInboxItem::feedbackId).contains(id);
        assertThat(access.canReadEvidence(id, admin)).isFalse();
        assertThat(access.canReadEvidence(id, student)).isFalse();
        assertThat(queries.detail(student, AccessLevel.STUDENT, id))
                .isInstanceOfSatisfying(FeedbackViews.StudentFeedbackDetail.class,
                        detail -> assertThat(detail.conclusion()).isNull());
        assertThat(queries.detail(admin, AccessLevel.ADMIN, id)).isInstanceOf(FeedbackViews.AdminFeedbackDetail.class);
        assertThat(reads).isZero();
        var scope = context.getBean(FeedbackMaterialScope.class);
        assertThat(scope.allowsMaterial(id, material)).isTrue();
        assertThat(scope.allowsMaterial(id, UUID.randomUUID())).isFalse();
        var takeover = handling.assign(admin, AccessLevel.ADMIN, id,
                new FeedbackCommands.Assignment("take_over", "接手", receipt.revision(), null));
        assertThat(access.canReadEvidence(id, admin)).isTrue();
        assertThatThrownBy(() -> handling.assign(admin, AccessLevel.ADMIN, id,
                new FeedbackCommands.Assignment("reassign", "转派", takeover.revision(), student)))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> assertThat(failure.status()).isEqualTo(409));
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of());
        assertThat(access.canReadEvidence(id, admin)).isFalse();
        assertThatThrownBy(() -> queries.detail(admin, AccessLevel.ADMIN, id)).isInstanceOf(FeedbackFailure.class);
        assertThat(reads).isZero();
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(admin));
        var accepted = handling.accept(admin, AccessLevel.ADMIN, id, takeover.revision());
        assertThatThrownBy(() -> queries.detail(admin, AccessLevel.TEACHER, id))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        var conclusion = new FeedbackCommands.Conclusion("已确认", "依据资料", true, accepted.revision());
        doThrow(new IllegalStateException("registration unavailable")).when(registration).register(any());
        assertThatThrownBy(() -> handling.conclude(admin, AccessLevel.ADMIN, id, conclusion))
                .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT feedback_stage FROM public.feedback WHERE feedback_id = ?",
                String.class, id)).isEqualTo("IN_PROGRESS");
        assertThat(jdbc.queryForObject("SELECT feedback_revision FROM public.feedback WHERE feedback_id = ?",
                Long.class, id)).isEqualTo(accepted.revision());
        assertThat(jdbc.queryForObject("SELECT conclusion_result FROM public.feedback WHERE feedback_id = ?",
                String.class, id)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.feedback_event WHERE feedback_id = ? "
                + "AND event_type = 'CONCLUDED'", Integer.class, id)).isZero();
        reset(registration);
        handling.conclude(admin, AccessLevel.ADMIN, id, conclusion);
        assertThat(queries.detail(student, AccessLevel.STUDENT, id))
                .isInstanceOfSatisfying(FeedbackViews.StudentFeedbackDetail.class,
                        detail -> assertThat(detail.conclusion().needRevision()).isTrue());
        assertThat(jdbc.queryForObject("SELECT feedback_stage FROM public.feedback WHERE feedback_id = ?",
                String.class, id)).isEqualTo("REPLIED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.feedback_event WHERE feedback_id = ? "
                + "AND event_type = 'CONCLUDED'", Integer.class, id)).isOne();
        assertThatThrownBy(() -> submissions.submit(student, AccessLevel.STUDENT, "other", request))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo("FB-4409");
                    assertThat(failure.details().get("existingFeedbackId")).isEqualTo(id);
                    assertThat(failure.details().get("existingStage")).isEqualTo("replied");
                });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_feedback_evidence", Integer.class)).isOne();
        handling.dispute(student, AccessLevel.STUDENT, id, new FeedbackCommands.Dispute("复核"));
        assertThat(access.canReadEvidence(id, admin)).isFalse();
        assertThat(queries.detail(admin, AccessLevel.ADMIN, id)).isInstanceOf(FeedbackViews.AdminFeedbackDetail.class);
        assertThat(reads).isZero();
        deletionRace(context, student, admin);
        assertThat(submissions.submit(student, AccessLevel.STUDENT, "answer", request)).isEqualTo(receipt);
    }

    private void deletionRace(ApplicationContext context, UUID student, UUID admin) throws Exception {
        var submissions = context.getBean(FeedbackSubmissions.class);
        var handling = context.getBean(FeedbackHandling.class);
        var queries = context.getBean(FeedbackQueries.class);
        var request = new FeedbackCommands.SubmitFeedback("citation", citation, "citation_issue", "引用有误", null, null, List.of());
        try (var threads = Executors.newFixedThreadPool(2)) {
            var submitted = threads.submit(() -> submissions.submit(student, AccessLevel.STUDENT, "citation", request));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var deleted = threads.submit(() -> jdbc.update(
                    "UPDATE public.qa_session SET deleted_at = clock_timestamp() WHERE id = ?", session));
            try {
                awaitBlockedDeletion();
            } finally {
                release.countDown();
            }
            var result = submitted.get(10, TimeUnit.SECONDS);
            assertThat(deleted.get(10, TimeUnit.SECONDS)).isOne();
            assertThatThrownBy(() -> submissions.submit(student, AccessLevel.STUDENT, "late", request))
                    .isInstanceOfSatisfying(FeedbackFailure.class, failure -> assertThat(failure.code()).isEqualTo("FB-4412"));
            var takeover = handling.assign(admin, AccessLevel.ADMIN, result.feedbackId(),
                    new FeedbackCommands.Assignment("take_over", "接手", result.revision(), null));
            var detail = (FeedbackViews.HandlerFeedbackDetail) queries.detail(admin, AccessLevel.ADMIN, result.feedbackId());
            assertThat(detail.evidence()).extracting(FeedbackViews.Evidence::versionId)
                    .containsExactly(question, answer, version);
            verifyReassignment(context, admin, result.feedbackId(), takeover.revision());
        }
    }

    private void verifyReassignment(ApplicationContext context, UUID admin, UUID feedbackId, long revision) {
        var handling = context.getBean(FeedbackHandling.class);
        var queries = context.getBean(FeedbackQueries.class);
        var administrators = context.getBean(ActiveAdministratorReader.class);
        UUID nextAdmin = UUID.randomUUID();
        when(context.getBean(FeedbackActors.class).find(nextAdmin))
                .thenReturn(Optional.of(new FeedbackActors.Actor(nextAdmin, "复核人", "admin", "review@example.test")));
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(admin, nextAdmin));
        assertThat(access.canReadEvidence(feedbackId, nextAdmin)).isFalse();
        handling.assign(admin, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("reassign", "复核引用", revision, nextAdmin));
        assertThat(access.canReadEvidence(feedbackId, admin)).isFalse();
        assertThat(queries.detail(admin, AccessLevel.ADMIN, feedbackId))
                .isInstanceOf(FeedbackViews.AdminFeedbackDetail.class);
        assertThat(access.canReadEvidence(feedbackId, nextAdmin)).isTrue();
        assertThat(queries.detail(nextAdmin, AccessLevel.ADMIN, feedbackId))
                .isInstanceOf(FeedbackViews.HandlerFeedbackDetail.class);
    }

    private void awaitBlockedDeletion() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Integer blocked = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database()"
                    + " AND query LIKE 'UPDATE public.qa_session SET deleted_at%'"
                    + " AND cardinality(pg_blocking_pids(pid)) > 0", Integer.class);
            if (Integer.valueOf(1).equals(blocked)) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        throw new AssertionError("Expected deletion to wait for the binding transaction");
    }
}
