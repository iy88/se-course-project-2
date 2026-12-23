package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import java.util.Locale;

/** Feedback problem categories and the target type each category belongs to. */
public enum FeedbackType {
    COURSE_METADATA("course_metadata", FeedbackPorts.TargetType.COURSE),
    CHAPTER_METADATA("chapter_metadata", FeedbackPorts.TargetType.CHAPTER),
    SECTION_CONTENT("section_content", FeedbackPorts.TargetType.SECTION),
    MATERIAL_CONTENT("material_content", FeedbackPorts.TargetType.MATERIAL),
    ANSWER_ERROR("answer_error", "answer"),
    CITATION_ISSUE("citation_issue", "citation");

    private final String wireValue;
    private final FeedbackPorts.TargetType targetType;

    private final String targetWireValue;

    FeedbackType(String wireValue, String targetWireValue) {
        this.wireValue = wireValue;
        this.targetType = null;
        this.targetWireValue = targetWireValue;
    }

    boolean isQa() {
        return targetType == null;
    }

    String targetWireValue() {
        return targetWireValue;
    }

    FeedbackType(String wireValue, FeedbackPorts.TargetType targetType) {
        this.targetWireValue = wire(targetType);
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
        if (!"answer".equals(rawTargetType) && !"citation".equals(rawTargetType)) {
            parseTargetType(rawTargetType);
        }
        for (FeedbackType candidate : values()) {
            if (candidate.wireValue.equals(rawType)) {
                if (!candidate.targetWireValue.equals(rawTargetType)) {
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
