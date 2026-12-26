package io.github.iy88.project2.qa.access;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.PracticeSource;
import io.github.iy88.project2.qa.prompt.QaPrompts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Verifies QA entry origins against the current formal course and material access. */
@Service
public class QaSourceAccess implements QaPorts.SourceAccess {
    private final CoursePorts courses;
    private final LearningPorts.CourseRecordTitles titles;
    private final MaterialSourcePorts materials;
    private final PracticeSource practices;

    public QaSourceAccess(CoursePorts courses, LearningPorts.CourseRecordTitles titles,
            MaterialSourcePorts materials) {
        this(courses, titles, materials, null);
    }

    @Autowired
    public QaSourceAccess(CoursePorts courses, LearningPorts.CourseRecordTitles titles,
            MaterialSourcePorts materials, PracticeSource practices) {
        this.practices = practices;
        this.courses = courses;
        this.titles = titles;
        this.materials = materials;
    }

    @Override
    public QaPorts.OriginSnapshot verifyPractice(UUID courseId, UUID sectionId, UUID versionId, Integer questionIndex) {
        var content = practices.context(courseId, sectionId, versionId, questionIndex);
        var active = courses.activeProjection(List.of(courseId), List.of()).courses().stream()
                .filter(c -> c.courseId().equals(courseId) && c.contentId().equals(content.contentId()))
                .findFirst().orElseThrow(QaAttachmentFailure::notFound);
        var publication = new CoursePorts.ActiveCourseIdentity(courseId, content.contentId(), active.publicationEpoch());
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.PRACTICE, courseId, sectionId, null,
                new QaViews.TitleSnapshots(content.courseName(), content.sectionTitle(), null),
                new QaPorts.PracticeSnapshot(versionId, questionIndex, publication, content.intro(),
                        QaPrompts.practice(content.questions())));
    }

    @Override
    public QaPorts.OriginSnapshot verifyOrigin(UUID actorId, QaPorts.OriginType type, UUID courseId,
            UUID sectionId, UUID materialVersionId) {
        if (type == null) {
            throw QaAttachmentFailure.invalidRequest("An origin type is required.");
        }
        return switch (type) {
            case DIRECT -> new QaPorts.OriginSnapshot(type, null, null, null,
                    new QaViews.TitleSnapshots(null, null, null));
            case PRACTICE -> throw QaAttachmentFailure.invalidRequest("A practice version is required.");
            case COURSE -> courseOrigin(actorId, courseId);
            case SECTION -> sectionOrigin(actorId, courseId, sectionId);
            case MATERIAL -> materialOrigin(actorId, courseId, sectionId, materialVersionId);
        };
    }

    private QaPorts.OriginSnapshot courseOrigin(UUID actorId, UUID courseId) {
        if (courseId == null) {
            throw QaAttachmentFailure.invalidRequest("A course identifier is required.");
        }
        requireActiveCourse(courseId);
        String courseTitle = readCurrentTitles(actorId, courseId, List.of()).courses().get(courseId);
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.COURSE, courseId, null, null,
                new QaViews.TitleSnapshots(courseTitle, null, null));
    }

    private QaPorts.OriginSnapshot sectionOrigin(UUID actorId, UUID courseId, UUID sectionId) {
        if (courseId == null || sectionId == null) {
            throw QaAttachmentFailure.invalidRequest("A course and section are required.");
        }
        requireActiveCourse(courseId);
        LearningPorts.CourseTitles sectionTitles = readCurrentTitles(actorId, courseId,
                List.of(new LearningPorts.SectionKey(courseId, sectionId)));
        String sectionTitle = sectionTitles.sections().get(new LearningPorts.SectionKey(courseId, sectionId));
        if (sectionTitle == null) {
            throw QaAttachmentFailure.notFound();
        }
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.SECTION, courseId, sectionId, null,
                new QaViews.TitleSnapshots(sectionTitles.courses().get(courseId), sectionTitle, null));
    }

    private QaPorts.OriginSnapshot materialOrigin(UUID actorId, UUID courseId, UUID sectionId,
            UUID materialVersionId) {
        if (courseId == null || materialVersionId == null) {
            throw QaAttachmentFailure.invalidRequest("A course and material version are required.");
        }
        MaterialSourcePorts.VersionSnapshot snapshot = requireOpenableMaterial(materialVersionId);
        CoursePorts.ActiveProjection projection;
        try {
            projection = courses.activeProjection(List.of(courseId), List.of(snapshot.materialId()));
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.unavailable();
        }
        boolean bound = projection != null && projection.bindings().stream()
                .anyMatch(binding -> binding.materialId().equals(snapshot.materialId())
                        && courseId.equals(binding.section().courseId())
                        && (sectionId == null || sectionId.equals(binding.section().sectionId())));
        if (!bound) {
            throw QaAttachmentFailure.notFound();
        }
        QaViews.TitleSnapshots names = sectionId == null
                ? courseOrigin(actorId, courseId).titleSnapshots()
                : sectionOrigin(actorId, courseId, sectionId).titleSnapshots();
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.MATERIAL, courseId, sectionId,
                materialVersionId, new QaViews.TitleSnapshots(names.courseTitle(), names.sectionTitle(),
                        snapshot.materialName()));
    }

    private MaterialSourcePorts.VersionSnapshot requireOpenableMaterial(UUID materialVersionId) {
        try {
            MaterialSourcePorts.VersionSnapshot snapshot = materials.findVersionSnapshot(materialVersionId)
                    .orElse(null);
            if (snapshot == null || !materials.isOpenable(materialVersionId).openable()) {
                throw QaAttachmentFailure.notFound();
            }
            return snapshot;
        } catch (QaAttachmentFailure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.unavailable();
        }
    }

    private LearningPorts.CourseTitles readCurrentTitles(UUID actorId, UUID courseId,
            List<LearningPorts.SectionKey> sections) {
        try {
            LearningPorts.CourseTitles result = titles.readCurrentTitles(actorId, List.of(courseId), sections);
            if (result == null) {
                throw QaAttachmentFailure.unavailable();
            }
            return result;
        } catch (QaAttachmentFailure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.unavailable();
        }
    }

    private void requireActiveCourse(UUID courseId) {
        CoursePorts.ActiveProjection projection;
        try {
            projection = courses.activeProjection(List.of(courseId), List.of());
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.unavailable();
        }
        if (projection.courses().stream().noneMatch(course -> course.courseId().equals(courseId))) {
            throw QaAttachmentFailure.notFound();
        }
    }
}
