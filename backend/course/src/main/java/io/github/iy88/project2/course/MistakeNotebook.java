package io.github.iy88.project2.course;

import io.github.iy88.project2.course.PracticeViews.Item;
import io.github.iy88.project2.course.PracticeViews.Target;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MistakeNotebook {
    private final PracticeService practices;
    @PersistenceContext
    EntityManager em;

    public MistakeNotebook(PracticeService practices) {
        this.practices = practices;
    }

    public record Entry(UUID mistakeId, Target target, UUID attemptId, int questionIndex, Item question,
            int selection, Instant addedAt) { }

    public record Page(List<Entry> items, int page, int size, long total) { }

    @Transactional
    public Entry add(UUID owner, UUID attemptId, int questionIndex) {
        var result = practices.result(owner, attemptId);
        if (questionIndex < 0 || questionIndex >= result.questions().size()) {
            throw CourseFailure.invalidInput("INVALID_QUESTION", "题号不存在。");
        }
        Item question = result.questions().get(questionIndex);
        int selection = result.selections().get(questionIndex);
        if (question.answer() == selection) {
            throw CourseFailure.invalidInput("CORRECT_ANSWER", "仅可加入答错的题目。");
        }
        Target target = result.summary().target();
        // Different attempts on the same version may concurrently add the same question.
        em.find(PracticeEntity.class, target.versionId(), LockModeType.PESSIMISTIC_WRITE);
        var prior = em.createQuery("""
                FROM MistakeEntity m WHERE m.accountId = :owner
                AND m.versionId = :version AND m.questionIndex = :idx
                """, MistakeEntity.class).setParameter("owner", owner).setParameter("version", target.versionId())
                .setParameter("idx", questionIndex).getResultList();
        if (!prior.isEmpty()) {
            return entry(prior.getFirst(), target);
        }
        var row = new MistakeEntity();
        row.id = UUID.randomUUID();
        row.accountId = owner;
        row.attemptId = attemptId;
        row.versionId = target.versionId();
        row.questionIndex = questionIndex;
        row.snapshot = PracticeRules.encode(question);
        row.selection = selection;
        row.addedAt = Instant.now();
        em.persist(row);
        return entry(row, target);
    }

    @Transactional
    public void remove(UUID owner, UUID id) {
        em.createQuery("DELETE FROM MistakeEntity m WHERE m.accountId = :owner AND m.id = :id")
                .setParameter("owner", owner).setParameter("id", id).executeUpdate();
    }

    @Transactional(readOnly = true)
    public Page list(UUID owner, UUID versionId, int page, int size) {
        String filter = " WHERE m.accountId = :owner" + (versionId == null ? "" : " AND m.versionId = :version");
        var count = em.createQuery("SELECT count(*) FROM MistakeEntity m" + filter, Long.class)
                .setParameter("owner", owner);
        var query = em.createQuery("""
                SELECT m, c.courseId, c.name, s.sectionId, s.title, c.id, c.revision
                FROM MistakeEntity m JOIN PracticeEntity p ON p.id = m.versionId
                JOIN CourseContentEntity c ON c.id = p.contentId
                LEFT JOIN CourseSectionEntity s ON s.contentId = c.id AND s.sectionId = p.sectionId
                """ + filter + " ORDER BY m.addedAt DESC, m.id DESC", Object[].class).setParameter("owner", owner);
        if (versionId != null) {
            count.setParameter("version", versionId);
            query.setParameter("version", versionId);
        }
        var items = query.setFirstResult((int) Math.min(Integer.MAX_VALUE, (long) (page - 1) * size))
                .setMaxResults(size).getResultList().stream().map(fields -> {
                    var row = (MistakeEntity) fields[0];
                    return entry(row, new Target((UUID) fields[1], (String) fields[2], (UUID) fields[3],
                            (String) fields[4], (UUID) fields[5], row.versionId, (long) fields[6]));
                }).toList();
        return new Page(items, page, size, count.getSingleResult());
    }

    private static Entry entry(MistakeEntity row, Target target) {
        return new Entry(row.id, target, row.attemptId, row.questionIndex, PracticeRules.item(row.snapshot),
                row.selection, row.addedAt);
    }
}
