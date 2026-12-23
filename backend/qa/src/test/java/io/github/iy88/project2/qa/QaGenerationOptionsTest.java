package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Test;

class QaGenerationOptionsTest {
    @Test
    void newRequestsDefaultToMediumAndDisableRewrite() {
        QaGenerationOptions.Resolved resolved = QaGenerationOptions.resolve(
                QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());

        assertThat(resolved.requested().queryRewriteEnabled()).isFalse();
        assertThat(resolved.requested().thinkingLevel()).isNull();
        assertThat(resolved.effective().queryRewriteEnabled()).isFalse();
        assertThat(resolved.effective().thinkingLevel()).isEqualTo("MEDIUM");
        assertThat(resolved.effective().providerEnableThinking()).isTrue();
        assertThat(resolved.version()).isEqualTo("qa-generation-options-v2");
        assertThat(resolved.fingerprint())
                .isEqualTo("4482e6add70c3972a84af20b9f92f1c6a0fcb3cd8dd049dafd5205f6747f83e4");
    }

    @Test
    void legacyProviderDefaultRetainsItsMeaningAndFingerprint() {
        QaGenerationOptions.Resolved legacy = QaGenerationOptions.resolve(
                QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.providerDefaultOnly());

        assertThat(legacy.requested().thinkingLevel()).isNull();
        assertThat(legacy.effective().thinkingLevel()).isEqualTo(QaGenerationOptions.PROVIDER_DEFAULT);
        assertThat(legacy.effective().providerEnableThinking()).isNull();
        assertThat(legacy.frozen().providerEnableThinking()).isNull();
        assertThat(legacy.version()).isEqualTo("qa-generation-options-v1");
        assertThat(legacy.fingerprint())
                .isEqualTo("46097a14a67b4a7685175ff25634824bbe5c550dbc16fcd56080009db29ffe96");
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
        assertThat(rewriteOnly.effective().thinkingLevel()).isEqualTo("MEDIUM");
        assertThat(thinkingOnly.effective().queryRewriteEnabled()).isFalse();
        assertThat(thinkingOnly.effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(thinkingOnly.effective().providerEnableThinking()).isFalse();
        assertThat(both.effective().queryRewriteEnabled()).isTrue();
        assertThat(both.effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(both.effective().providerEnableThinking()).isFalse();
        assertThat(Set.of(rewriteOnly.fingerprint(), thinkingOnly.fingerprint(), both.fingerprint()))
                .hasSize(3);
    }

    @Test
    void unverifiedModelRejectsEveryThinkingLevelIncludingTheDefault() {
        QaGenerationOptions.Policy policy = QaGenerationOptions.Policy.unverifiedModel();
        for (QaGenerationOptions.ThinkingLevel level : QaGenerationOptions.ThinkingLevel.values()) {
            assertThatThrownBy(() -> QaGenerationOptions.resolve(
                    new QaGenerationOptions.Request(false, level), policy))
                    .isInstanceOfSatisfying(QaGenerationOptions.UnsupportedOptionException.class,
                            failure -> {
                                assertThat(failure.errorCode()).isEqualTo("QA_MODEL_OPTION_UNSUPPORTED");
                                assertThat(failure.field()).isEqualTo("options.thinkingLevel");
                            });
        }
        assertThatThrownBy(() -> QaGenerationOptions.resolve(null, policy))
                .isInstanceOfSatisfying(QaGenerationOptions.UnsupportedOptionException.class,
                        failure -> assertThat(failure.field()).isEqualTo("options.thinkingLevel"));
        assertThat(QaGenerationOptions.capabilities(policy).supportedThinkingLevels()).isEmpty();
    }

    @Test
    void checksRewriteSupportIndependentlyOfThinkingLevels() {
        QaGenerationOptions.Policy rewriteDisabled = new QaGenerationOptions.Policy(QaGenerationOptions.OPTIONS_VERSION, false, Set.of());
        assertThatThrownBy(() -> QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, null), rewriteDisabled))
                .isInstanceOfSatisfying(QaGenerationOptions.UnsupportedOptionException.class, failure -> {
                    assertThat(failure.field()).isEqualTo("options.queryRewriteEnabled");
                    assertThat(failure.errorCode()).isEqualTo("QA_MODEL_OPTION_UNSUPPORTED");
                });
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
        assertThat(view.version()).isEqualTo("qa-generation-options-v2");
        QaViews.GenerationCapabilitiesView capabilities = QaGenerationOptions.capabilities(
                QaGenerationOptions.Policy.dashScopeVerified());
        assertThat(capabilities.queryRewriteEnabledSupported()).isTrue();
        assertThat(capabilities.queryRewriteEnabledDefault()).isFalse();
        assertThat(capabilities.supportedThinkingLevels()).containsExactly("OFF", "LOW", "MEDIUM", "HIGH");
        assertThat(capabilities.defaultThinkingLevel()).isEqualTo("MEDIUM");
    }
}
