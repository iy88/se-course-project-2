package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaGenerationOptions;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
class QaGenerationOptionsColumns {
    @Column(name = "requested_query_rewrite_enabled", nullable = false)
    private boolean requestedQueryRewriteEnabled;

    @Column(name = "requested_thinking_level")
    private String requestedThinkingLevel;

    @Column(name = "effective_query_rewrite_enabled", nullable = false)
    private boolean effectiveQueryRewriteEnabled;

    @Column(name = "effective_thinking_level", nullable = false)
    private String effectiveThinkingLevel;

    @Column(name = "options_version", nullable = false)
    private String optionsVersion;

    @Column(name = "options_fingerprint", nullable = false)
    private String optionsFingerprint;

    protected QaGenerationOptionsColumns() {
    }

    QaGenerationOptionsColumns(QaGenerationOptions.Resolved options) {
        if (options == null) {
            throw new IllegalArgumentException("generation options are required");
        }
        QaGenerationOptions.Resolved frozen = options;
        this.requestedQueryRewriteEnabled = frozen.requested().queryRewriteEnabled();
        this.requestedThinkingLevel = frozen.requested().thinkingLevel() == null
                ? null : frozen.requested().thinkingLevel().name();
        this.effectiveQueryRewriteEnabled = frozen.effective().queryRewriteEnabled();
        this.effectiveThinkingLevel = frozen.effective().thinkingLevel();
        this.optionsVersion = frozen.version();
        this.optionsFingerprint = frozen.fingerprint();
    }

    QaGenerationOptions.Resolved resolved() {
        String requestedLevel = requestedThinkingLevel;
        String effectiveLevel = effectiveThinkingLevel;
        if (effectiveLevel == null) {
            throw new IllegalStateException("effective thinking level is required");
        }
        return new QaGenerationOptions.Resolved(
                new QaGenerationOptions.Request(requestedQueryRewriteEnabled,
                        requestedLevel == null ? null : QaGenerationOptions.ThinkingLevel.valueOf(requestedLevel)),
                new QaGenerationOptions.Effective(effectiveQueryRewriteEnabled, effectiveLevel),
                optionsVersion, optionsFingerprint);
    }
}
