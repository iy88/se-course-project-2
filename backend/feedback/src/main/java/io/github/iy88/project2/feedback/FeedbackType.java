package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import java.util.Locale;

/** Feedback problem categories and the target type each category belongs to. */
public enum FeedbackType {
    COURSE_METADATA("course_metadata", FeedbackPorts.TargetType.COURSE),
    CHAPTER_METADATA("chapter_metadata", FeedbackPorts.TargetType.CHAPTER),
    SECTION_CONTENT("section_content", FeedbackPorts.TargetType.SECTION),
    MATERIAL_CONTENT("material_content", FeedbackPorts.TargetType.MATERIAL);

    private final String wireValue;
    private final FeedbackPorts.TargetType targetType;

    FeedbackType(String wireValue, FeedbackPorts.TargetType targetType) {
        this.wireValue = wireValue;
        this.targetType = targetType;
    }

    public String wireValue() {
        return wireValue;
    }

    public FeedbackPorts.TargetType targetType() {
        return targetType;
    }

    /** Resolves the submitted pair and rejects a category that does not belong to the target. */
    public static FeedbackType parse(String rawTargetType, String rawType) {
        FeedbackPorts.TargetType targetType = parseTargetType(rawTargetType);
        for (FeedbackType candidate : values()) {
            if (candidate.wireValue.equals(rawType)) {
                if (candidate.targetType != targetType) {
                    throw FeedbackFailure.input("type");
                }
                return candidate;
            }
        }
        throw FeedbackFailure.input("type");
    }

    public static FeedbackPorts.TargetType parseTargetType(String rawTargetType) {
        if (rawTargetType != null) {
            for (FeedbackPorts.TargetType candidate : FeedbackPorts.TargetType.values()) {
                if (wire(candidate).equals(rawTargetType)) {
                    return candidate;
                }
            }
        }
        throw FeedbackFailure.input("targetType");
    }

    public static String wire(FeedbackPorts.TargetType targetType) {
        return targetType.name().toLowerCase(Locale.ROOT);
    }
}
