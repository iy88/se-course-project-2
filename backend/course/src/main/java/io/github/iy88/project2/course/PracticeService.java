package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PracticeSource;
import io.github.iy88.project2.course.PracticeViews.Edit;
import io.github.iy88.project2.course.PracticeViews.Favorite;
import io.github.iy88.project2.course.PracticeViews.Item;
import io.github.iy88.project2.course.PracticeViews.Paper;
import io.github.iy88.project2.course.PracticeViews.Result;
import io.github.iy88.project2.course.PracticeViews.Submission;
import io.github.iy88.project2.course.PracticeViews.Summary;
import io.github.iy88.project2.course.PracticeViews.Target;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class PracticeService extends CourseSupport implements PracticeSource {
    private final PracticeRepository practices;

    public PracticeService(CourseRepository repo, CourseAccountNames names, MaterialPorts materials,
            PracticeRepository practices) {
        super(repo, names, materials);
        this.practices = practices;
    }

    @Transactional
    public CourseViews.DraftRevision edit(Actor actor, UUID courseId, Edit edit) {
        var course = requireEditor(courseId, actor);
        if (edit.draftRevision() == null) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "缺少草稿版本。");
        }
        var questions = PracticeRules.validate(edit.questions());
        bumpRevision(courseId, edit.draftRevision(), course);
        var draft = draft(courseId);
        sectionTitle(draft.id, edit.sectionId());
        var prior = practices.paper(draft.id, edit.sectionId());
        if (questions.isEmpty()) {
            prior.ifPresent(repo::remove);
        } else {
            var paper = prior.orElseGet(PracticeEntity::new);
            paper.questions = PracticeRules.encode(questions);
            if (prior.isEmpty()) {
                paper.id = UUID.randomUUID();
                paper.contentId = draft.id;
                paper.sectionId = edit.sectionId();
                repo.persist(paper);
            }
        }
        repo.flush();
        return new CourseViews.DraftRevision(edit.draftRevision() + 1);
    }

    public Paper read(UUID owner, UUID courseId, UUID sectionId) {
        var content = published(requireCourse(courseId));
        var version = practices.paper(content.id, sectionId).orElseThrow(PracticeService::missing);
        return new Paper(target(content, version), PracticeRules.items(version).stream().map(Item::question).toList(),
                practices.favorite(owner, courseId, sectionId).isPresent());
    }

    @Override
    public Context context(UUID courseId, UUID sectionId, UUID versionId, Integer questionIndex) {
        var content = published(requireCourse(courseId));
        var version = practices.paper(content.id, sectionId).filter(p -> p.id.equals(versionId))
                .orElseThrow(PracticeService::missing);
        return new Context(content.id, content.name, content.intro, sectionTitle(content.id, sectionId),
                PracticeRules.context(PracticeRules.items(version), questionIndex));
    }

    @Transactional
    public Result submit(UUID owner, UUID courseId, Submission input) {
        var content = published(lock(courseId));
        if (input.versionId() == null) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "缺少试卷版本。");
        }
        var version = practices.version(input.versionId());
        if (version == null || !content.id.equals(version.contentId)) {
            throw CourseFailure.conflict("PRACTICE_CHANGED", "练习已更新，请重新打开。");
        }
        var items = PracticeRules.items(version);
        var attempt = new PracticeAttemptEntity();
        attempt.id = UUID.randomUUID();
        attempt.accountId = owner;
        attempt.versionId = version.id;
        attempt.correctCount = PracticeRules.grade(items, input.selections());
        attempt.selections = PracticeRules.encode(input.selections());
        attempt.submittedAt = Instant.now();
        repo.persist(attempt);
        return new Result(new Summary(target(content, version), attempt.id, attempt.submittedAt,
                attempt.correctCount, items.size()), input.selections(), items);
    }

    public Result result(UUID owner, UUID attemptId) {
        var attempt = practices.attempt(owner, attemptId).orElseThrow(PracticeService::missing);
        var version = practices.version(attempt.versionId);
        var content = repo.content(version.contentId).orElseThrow(PracticeService::missing);
        var items = PracticeRules.items(version);
        return new Result(new Summary(target(content, version), attempt.id, attempt.submittedAt,
                attempt.correctCount, items.size()), PracticeRules.selections(attempt), items);
    }

    public PracticeViews.Page list(UUID owner, boolean favorites, int page, int size, UUID courseId) {
        return practices.list(owner, favorites, page, size, courseId);
    }

    @Transactional
    public PracticeViews.Saved setFavorite(UUID owner, UUID courseId, Favorite input) {
        var course = lock(courseId);
        boolean saved = requireSaved(input.saved());
        var previous = practices.favorite(owner, courseId, input.sectionId());
        if (!saved) {
            previous.ifPresent(repo::remove);
        } else {
            if (!repo.hasPractice(published(course).id, input.sectionId())) {
                throw missing();
            }
            if (previous.isEmpty()) {
                var row = new PracticeFavoriteEntity();
                row.id = UUID.randomUUID();
                row.accountId = owner;
                row.courseId = courseId;
                row.sectionId = input.sectionId();
                row.savedAt = Instant.now();
                repo.persist(row);
            }
        }
        return new PracticeViews.Saved(saved);
    }

    public PracticeViews.SavedPage courses(UUID owner, int page, int size) {
        return practices.courses(owner, page, size);
    }

    public PracticeViews.Saved courseFavorite(UUID owner, UUID courseId) {
        published(requireCourse(courseId));
        return new PracticeViews.Saved(practices.savedCourse(owner, courseId).isPresent());
    }

    @Transactional
    public PracticeViews.Saved setCourseFavorite(UUID owner, UUID courseId, PracticeViews.Saved input) {
        var course = lock(courseId);
        boolean saved = requireSaved(input.saved());
        var previous = practices.savedCourse(owner, courseId);
        if (!saved) {
            previous.ifPresent(repo::remove);
        } else {
            published(course);
            if (previous.isEmpty()) {
                var row = new CourseFavoriteEntity();
                row.id = UUID.randomUUID();
                row.accountId = owner;
                row.courseId = courseId;
                row.savedAt = Instant.now();
                repo.persist(row);
            }
        }
        return input;
    }

    private static boolean requireSaved(Boolean value) {
        if (value == null) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "缺少收藏状态。");
        }
        return value;
    }

    private CourseEntity lock(UUID courseId) {
        return repo.course(courseId, true).orElseThrow(PracticeService::missing);
    }

    private Target target(CourseContentEntity content, PracticeEntity paper) {
        return new Target(content.courseId, content.name, paper.sectionId, sectionTitle(content.id, paper.sectionId),
                content.id, paper.id, content.revision);
    }

    private String sectionTitle(UUID contentId, UUID sectionId) {
        return sectionId == null ? null : repo.section(contentId, sectionId)
                .orElseThrow(PracticeService::missing).title;
    }

    private static CourseFailure missing() {
        return CourseFailure.notFound("PRACTICE_NOT_FOUND", "无法打开该练习。");
    }
}
