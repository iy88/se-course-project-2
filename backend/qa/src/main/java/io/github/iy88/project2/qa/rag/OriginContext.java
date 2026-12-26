package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

/** Versioned, prompt-safe description of the session origin; identifiers are deliberately omitted. */
public record OriginContext(int version, QaPorts.OriginType type, String courseTitle,
        String sectionTitle, String materialTitle, QaPorts.PracticeSnapshot practice) {
    public OriginContext(int version, QaPorts.OriginType type, String courseTitle,
            String sectionTitle, String materialTitle) {
        this(version, type, courseTitle, sectionTitle, materialTitle, null);
    }

    public static final int CURRENT_VERSION = 1;

    public OriginContext {
        if (version < 1) {
            throw new IllegalArgumentException("An origin context version must be positive");
        }
        if (type == null) {
            throw new IllegalArgumentException("An origin context requires its origin type");
        }
        courseTitle = normalize(courseTitle);
        sectionTitle = normalize(sectionTitle);
        materialTitle = normalize(materialTitle);
    }

    public OriginContext(QaPorts.OriginType type, String courseTitle, String sectionTitle,
            String materialTitle) {
        this(CURRENT_VERSION, type, courseTitle, sectionTitle, materialTitle);
    }

    public static OriginContext from(QaPorts.OriginSnapshot snapshot) {
        if (snapshot == null || snapshot.type() == null) {
            throw new IllegalArgumentException("A frozen origin snapshot is required");
        }
        QaViews.TitleSnapshots titles = snapshot.titleSnapshots();
        if (titles == null) {
            return new OriginContext(CURRENT_VERSION, snapshot.type(), null, null, null);
        }
        return new OriginContext(CURRENT_VERSION, snapshot.type(), titles.courseTitle(),
                titles.sectionTitle(), titles.materialTitle(), snapshot.practice());
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value;
    }

}
