package io.github.iy88.project2.qa.access;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Verifies QA entry origins against the current formal course and material access. */
@Service
public class QaSourceAccess implements QaPorts.SourceAccess {
    private final CoursePorts courses;
    private final LearningPorts.CourseRecordTitles titles;
    private final MaterialSourcePorts materials;

    public QaSourceAccess(CoursePorts courses, LearningPorts.CourseRecordTitles titles,
            MaterialSourcePorts materials) {
        this.courses = courses;
        this.titles = titles;
        this.materials = materials;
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
            case COURSE -> courseOrigin(actorId, courseId);
            case SECTION -> sectionOrigin(actorId, courseId, sectionId);
            case MATERIAL -> materialOrigin(actorId, courseId, materialVersionId);
        };
    }

    private QaPorts.OriginSnapshot courseOrigin(UUID actorId, UUID courseId) {
        if (courseId == null) {
            throw QaAttachmentFailure.invalidRequest("A course identifier is required.");
        }
        requireActiveCourse(courseId);
        String courseTitle = titles.readCurrentTitles(actorId, List.of(courseId), List.of())
                .courses().get(courseId);
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.COURSE, courseId, null, null,
                new QaViews.TitleSnapshots(courseTitle, null, null));
    }

    private QaPorts.OriginSnapshot sectionOrigin(UUID actorId, UUID courseId, UUID sectionId) {
        if (courseId == null || sectionId == null) {
            throw QaAttachmentFailure.invalidRequest("A course and section are required.");
        }
        requireActiveCourse(courseId);
        LearningPorts.CourseTitles sectionTitles = titles.readCurrentTitles(actorId, List.of(courseId),
                List.of(new LearningPorts.SectionKey(courseId, sectionId)));
        String sectionTitle = sectionTitles.sections().get(new LearningPorts.SectionKey(courseId, sectionId));
        if (sectionTitle == null) {
            throw QaAttachmentFailure.notFound();
        }
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.SECTION, courseId, sectionId, null,
                new QaViews.TitleSnapshots(sectionTitles.courses().get(courseId), sectionTitle, null));
    }

    private QaPorts.OriginSnapshot materialOrigin(UUID actorId, UUID courseId, UUID materialVersionId) {
        if (materialVersionId == null) {
            throw QaAttachmentFailure.invalidRequest("A material version is required.");
        }
        MaterialSourcePorts.VersionSnapshot snapshot;
        try {
            snapshot = materials.findVersionSnapshot(materialVersionId).orElse(null);
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.unavailable();
        }
        if (snapshot == null || !materials.isOpenable(materialVersionId).openable()) {
            throw QaAttachmentFailure.notFound();
        }
        String courseTitle = null;
        if (courseId != null) {
            requireActiveCourse(courseId);
            boolean bound = courses.activeProjection(List.of(courseId), List.of(snapshot.materialId()))
                    .sectionBindings().stream().anyMatch(binding -> binding.materialId().equals(snapshot.materialId()));
            if (!bound) {
                throw QaAttachmentFailure.notFound();
            }
            courseTitle = titles.readCurrentTitles(actorId, List.of(courseId), List.of())
                    .courses().get(courseId);
        }
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.MATERIAL, courseId, null, materialVersionId,
                new QaViews.TitleSnapshots(courseTitle, null, snapshot.materialName()));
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
