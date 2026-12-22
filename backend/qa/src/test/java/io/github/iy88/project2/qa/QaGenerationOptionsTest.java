package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QaGenerationOptionsTest {
    @Test
    void defaultsPreserveProviderThinkingAndDisableRewrite() {
        QaGenerationOptions.Resolved resolved = QaGenerationOptions.resolve(
                QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());

        assertThat(resolved.requested().queryRewriteEnabled()).isFalse();
        assertThat(resolved.requested().thinkingLevel()).isNull();
        assertThat(resolved.effective().queryRewriteEnabled()).isFalse();
        assertThat(resolved.effective().thinkingLevel()).isEqualTo(QaGenerationOptions.PROVIDER_DEFAULT);
        assertThat(resolved.effective().providerEnableThinking()).isNull();
        assertThat(resolved.version()).isEqualTo("qa-generation-options-v1");
        assertThat(resolved.fingerprint())
                .isEqualTo("46097a14a67b4a7685175ff25634824bbe5c550dbc16fcd56080009db29ffe96");
        assertThat(resolved.fingerprint()).isEqualTo(QaGenerationOptions.defaultResolved().fingerprint());
        assertThat(resolved.defaultFreeze()).isTrue();
    }

    @Test
    void rewriteAndThinkingLevelResolveIndependentlyAndChangeTheFingerprint() {
        QaGenerationOptions.Policy policy = QaGenerationOptions.Policy.dashScopeVerified();
        QaGenerationOptions.Resolved rewriteOnly = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, null), policy);
        QaGenerationOptions.Resolved thinkingOnly = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.OFF), policy);
        QaGenerationOptions.Resolved both = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF), policy);

        assertThat(rewriteOnly.effective().queryRewriteEnabled()).isTrue();
        assertThat(rewriteOnly.effective().thinkingLevel()).isEqualTo(QaGenerationOptions.PROVIDER_DEFAULT);
        assertThat(thinkingOnly.effective().queryRewriteEnabled()).isFalse();
        assertThat(thinkingOnly.effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(thinkingOnly.effective().providerEnableThinking()).isFalse();
        assertThat(both.effective().queryRewriteEnabled()).isTrue();
        assertThat(both.effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(both.effective().providerEnableThinking()).isFalse();
        assertThat(Set.of(rewriteOnly.fingerprint(), thinkingOnly.fingerprint(), both.fingerprint()))
                .hasSize(3);
        assertThat(rewriteOnly.defaultFreeze()).isFalse();
        assertThat(thinkingOnly.defaultFreeze()).isFalse();
    }

    @Test
    void verifiedBudgetsAndUnsupportedModelOptionsHaveStableSemantics() {
        QaGenerationOptions.Policy policy = QaGenerationOptions.Policy.providerDefaultOnly();
        for (QaGenerationOptions.ThinkingLevel level : List.of(
                QaGenerationOptions.ThinkingLevel.LOW, QaGenerationOptions.ThinkingLevel.MEDIUM,
                QaGenerationOptions.ThinkingLevel.HIGH)) {
            assertThatThrownBy(() -> QaGenerationOptions.resolve(
                    new QaGenerationOptions.Request(false, level), policy))
                    .isInstanceOfSatisfying(QaGenerationOptions.UnsupportedOptionException.class,
                            failure -> {
                                assertThat(failure.errorCode()).isEqualTo("QA_MODEL_OPTION_UNSUPPORTED");
                                assertThat(failure.field()).isEqualTo("options.thinkingLevel");
                            });
        }
        QaGenerationOptions.Policy providerOnly = QaGenerationOptions.Policy.providerDefaultOnly();
        assertThatThrownBy(() -> QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.OFF), providerOnly))
                .isInstanceOf(QaGenerationOptions.UnsupportedOptionException.class);
        QaGenerationOptions.Resolved detachedRewrite = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, null), providerOnly);
        assertThat(detachedRewrite.effective().queryRewriteEnabled()).isTrue();
        assertThat(detachedRewrite.effective().thinkingLevel())
                .isEqualTo(QaGenerationOptions.PROVIDER_DEFAULT);
        QaGenerationOptions.Policy rewriteDisabled = new QaGenerationOptions.Policy(
                QaGenerationOptions.OPTIONS_VERSION, false, Set.of());
        assertThatThrownBy(() -> QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, null), rewriteDisabled))
                .isInstanceOfSatisfying(QaGenerationOptions.UnsupportedOptionException.class, failure -> {
                    assertThat(failure.field()).isEqualTo("options.queryRewriteEnabled");
                    assertThat(failure.errorCode()).isEqualTo("QA_MODEL_OPTION_UNSUPPORTED");
                });
        QaGenerationOptions.Resolved defaults = QaGenerationOptions.resolve(null, providerOnly);
        assertThat(defaults.defaultFreeze()).isTrue();
    }

    @Test
    void semanticHashAndSnapshotViewsIncludeFrozenOptions() {
        QaGenerationOptions.Resolved first = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF),
                QaGenerationOptions.Policy.dashScopeVerified());
        QaGenerationOptions.Resolved second = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, null),
                QaGenerationOptions.Policy.dashScopeVerified());

        assertThat(QaGenerationOptions.semanticPayloadHash("base", first))
                .isEqualTo(QaGenerationOptions.semanticPayloadHash("base", first))
                .isNotEqualTo(QaGenerationOptions.semanticPayloadHash("base", second));
        QaViews.GenerationOptionsView view = QaGenerationOptions.view(first);
        assertThat(view.requested().queryRewriteEnabled()).isTrue();
        assertThat(view.requested().thinkingLevel()).isEqualTo("OFF");
        assertThat(view.effective().queryRewriteEnabled()).isTrue();
        assertThat(view.effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(view.version()).isEqualTo("qa-generation-options-v1");
        QaViews.GenerationCapabilitiesView capabilities = QaGenerationOptions.capabilities(
                QaGenerationOptions.Policy.dashScopeVerified());
        assertThat(capabilities.queryRewriteEnabledSupported()).isTrue();
        assertThat(capabilities.queryRewriteEnabledDefault()).isFalse();
        assertThat(capabilities.supportedThinkingLevels()).containsExactly("OFF", "LOW", "MEDIUM", "HIGH");
        assertThat(capabilities.defaultThinkingLevel()).isEqualTo("PROVIDER_DEFAULT");
    }
}
