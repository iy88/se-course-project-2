package io.github.iy88.project2.qa;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Frozen generation options shared by QA intake, snapshot reads, messaging payloads and model
 * execution. {@code queryRewriteEnabled} and {@code thinkingLevel} are resolved independently.
 */
public final class QaGenerationOptions {
    public static final String OPTIONS_VERSION = "qa-generation-options-v2";
    public static final String LEGACY_OPTIONS_VERSION = "qa-generation-options-v1";
    public static final String PROVIDER_DEFAULT = "PROVIDER_DEFAULT";
    public static final String UNSUPPORTED_CODE = "QA_MODEL_OPTION_UNSUPPORTED";
    public static final String CONFLICT_CODE = "REQUEST_ID_REUSED";

    private QaGenerationOptions() {
    }

    /** Explicit thinking levels exposed by the public contract. Unsupported levels are rejected. */
    public enum ThinkingLevel {
        OFF,
        LOW,
        MEDIUM,
        HIGH;

        /** Maps a verified level to the provider's existing boolean switch; null means omitted. */
        public Boolean providerEnableThinking() {
            return this != OFF;
        }
    }

    /** Normalized caller request. A null thinking level means the caller omitted the option. */
    public record Request(Boolean queryRewriteEnabled, ThinkingLevel thinkingLevel) {
        public Request {
            queryRewriteEnabled = queryRewriteEnabled != null && queryRewriteEnabled;
        }

        public static Request defaults() {
            return new Request(false, null);
        }
    }

    /** Effective frozen options actually consumed by execution and displayed in history. */
    public record Effective(boolean queryRewriteEnabled, String thinkingLevel) {
        public Effective {
            if (thinkingLevel == null || thinkingLevel.isBlank()) {
                throw new IllegalArgumentException("effective thinkingLevel is required");
            }
            if (!PROVIDER_DEFAULT.equals(thinkingLevel)) {
                ThinkingLevel.valueOf(thinkingLevel);
            }
        }

        /** The provider parameter derived from this frozen value; null preserves provider default. */
        public Boolean providerEnableThinking() {
            return PROVIDER_DEFAULT.equals(thinkingLevel)
                    ? null : ThinkingLevel.valueOf(thinkingLevel).providerEnableThinking();
        }
    }

    /** Model capability declaration used to resolve and reject options during acceptance. */
    public record Policy(String version, boolean queryRewriteSupported,
            Set<ThinkingLevel> supportedThinkingLevels) {
        public Policy {
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("options policy version must not be blank");
            }
            if (supportedThinkingLevels == null) {
                supportedThinkingLevels = Set.of();
            }
            supportedThinkingLevels = Set.copyOf(supportedThinkingLevels);
        }

        /** The v1 policy used to reconstruct legacy provider-default snapshots. */
        public static Policy providerDefaultOnly() {
            return new Policy(LEGACY_OPTIONS_VERSION, true, Set.of());
        }

        /** No thinking level has been verified for this model. */
        public static Policy unverifiedModel() {
            return new Policy(OPTIONS_VERSION, true, EnumSet.noneOf(ThinkingLevel.class));
        }

        /** Policy for the adapter behaviour verified in DashScopeGenerationProvider. */
        public static Policy dashScopeVerified() {
            return new Policy(OPTIONS_VERSION, true, EnumSet.allOf(ThinkingLevel.class));
        }

        public List<String> supportedThinkingLevelNames() {
            List<String> names = new ArrayList<>();
            for (ThinkingLevel level : ThinkingLevel.values()) {
                if (supportedThinkingLevels.contains(level)) {
                    names.add(level.name());
                }
            }
            return List.copyOf(names);
        }

        private ThinkingLevel defaultThinkingLevel() {
            return LEGACY_OPTIONS_VERSION.equals(version) || version.startsWith(LEGACY_OPTIONS_VERSION + ":")
                    ? null : ThinkingLevel.MEDIUM;
        }
    }

    /** Full resolved and frozen configuration persisted on one accepted generation. */
    public record Resolved(Request requested, Effective effective, String version, String fingerprint) {
        public Resolved {
            Objects.requireNonNull(requested, "requested");
            Objects.requireNonNull(effective, "effective");
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("options version must not be blank");
            }
            if (fingerprint == null || fingerprint.isBlank()) {
                throw new IllegalArgumentException("options fingerprint must not be blank");
            }
        }

        public Frozen frozen() {
            return new Frozen(effective.queryRewriteEnabled(), effective.thinkingLevel(), version,
                    fingerprint);
        }

    }

    /** Compact frozen projection carried by task payloads; never contains prompts or secrets. */
    public record Frozen(boolean queryRewriteEnabled, String thinkingLevel, String version,
            String fingerprint) {
        public Frozen {
            if (thinkingLevel == null || thinkingLevel.isBlank()) {
                throw new IllegalArgumentException("frozen thinkingLevel is required");
            }
            if (!PROVIDER_DEFAULT.equals(thinkingLevel)) {
                ThinkingLevel.valueOf(thinkingLevel);
            }
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("frozen options version must not be blank");
            }
            if (fingerprint == null || fingerprint.isBlank()) {
                throw new IllegalArgumentException("frozen options fingerprint must not be blank");
            }
        }

        public Boolean providerEnableThinking() {
            return PROVIDER_DEFAULT.equals(thinkingLevel)
                    ? null : ThinkingLevel.valueOf(thinkingLevel).providerEnableThinking();
        }
    }

    /** Thrown when a syntactically valid option is not verified for the configured model. */
    public static final class UnsupportedOptionException extends IllegalArgumentException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private final String field;

        public UnsupportedOptionException(String field, String message) {
            super(message);
            this.field = Objects.requireNonNull(field, "field");
        }

        public String errorCode() {
            return UNSUPPORTED_CODE;
        }

        public String field() {
            return field;
        }
    }

    /** Thrown when the same session requestId is replayed with different semantic content. */
    public static final class RequestConflictException extends IllegalStateException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public RequestConflictException() {
            super("generation request conflicts with an existing request");
        }

        public String errorCode() {
            return CONFLICT_CODE;
        }
    }

    /** Resolves, validates and fingerprints the requested options against a model policy. */
    public static Resolved resolve(Request requested, Policy policy) {
        Objects.requireNonNull(policy, "policy");
        Request normalized = requested == null ? Request.defaults() : requested;
        if (normalized.queryRewriteEnabled() && !policy.queryRewriteSupported()) {
            throw new UnsupportedOptionException("options.queryRewriteEnabled",
                    "Query rewrite is not supported by the configured model");
        }
        ThinkingLevel level = normalized.thinkingLevel() == null
                ? policy.defaultThinkingLevel() : normalized.thinkingLevel();
        if (level != null && !policy.supportedThinkingLevels().contains(level)) {
            throw new UnsupportedOptionException("options.thinkingLevel",
                    "Thinking level " + level.name() + " is not supported by the configured model");
        }
        Effective effective = new Effective(normalized.queryRewriteEnabled(),
                level == null ? PROVIDER_DEFAULT : level.name());
        String fingerprint = fingerprint(normalized, effective, policy.version());
        return new Resolved(normalized, effective, policy.version(), fingerprint);
    }

    public static String fingerprint(Request requested, Effective effective, String version) {
        Objects.requireNonNull(requested, "requested");
        Objects.requireNonNull(effective, "effective");
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("options version must not be blank");
        }
        String requestedLevel = requested.thinkingLevel() == null
                ? "-" : requested.thinkingLevel().name();
        String canonical = "options\n" + lengthPrefixed(version)
                + "\nrequested.queryRewriteEnabled=" + requested.queryRewriteEnabled()
                + "\nrequested.thinkingLevel=" + lengthPrefixed(requestedLevel)
                + "\neffective.queryRewriteEnabled=" + effective.queryRewriteEnabled()
                + "\neffective.thinkingLevel=" + lengthPrefixed(effective.thinkingLevel());
        return digest(canonical);
    }

    /**
     * Semantic request hash including the frozen option fingerprint. Callers may pass their base
     * payload hash; intake still compares the frozen fingerprint so divergent options conflict.
     */
    public static String semanticPayloadHash(String basePayloadHash, Resolved resolved) {
        if (basePayloadHash == null || basePayloadHash.isBlank()) {
            throw new IllegalArgumentException("basePayloadHash must not be blank");
        }
        Objects.requireNonNull(resolved, "resolved");
        return digest("payload\n" + lengthPrefixed(basePayloadHash) + "\noptions\n"
                + lengthPrefixed(resolved.version()) + "\n" + lengthPrefixed(resolved.fingerprint()));
    }

    public static QaViews.GenerationOptionsView view(Resolved resolved) {
        Objects.requireNonNull(resolved, "resolved");
        String requestedLevel = resolved.requested().thinkingLevel() == null
                ? null : resolved.requested().thinkingLevel().name();
        return new QaViews.GenerationOptionsView(
                new QaViews.RequestedGenerationOptionsView(
                        resolved.requested().queryRewriteEnabled(), requestedLevel),
                new QaViews.EffectiveGenerationOptionsView(
                        resolved.effective().queryRewriteEnabled(), resolved.effective().thinkingLevel()),
                resolved.version());
    }

    public static QaViews.GenerationCapabilitiesView capabilities(Policy policy) {
        Objects.requireNonNull(policy, "policy");
        ThinkingLevel defaultLevel = policy.defaultThinkingLevel();
        return new QaViews.GenerationCapabilitiesView(policy.queryRewriteSupported(), false,
                policy.supportedThinkingLevelNames(), defaultLevel == null ? PROVIDER_DEFAULT : defaultLevel.name(),
                policy.version());
    }

    public static Resolved fromView(QaViews.GenerationOptionsView view, Policy policy) {
        Objects.requireNonNull(view, "view");
        ThinkingLevel requestedLevel = view.requested().thinkingLevel() == null
                ? null : ThinkingLevel.valueOf(view.requested().thinkingLevel());
        Request requested = new Request(view.requested().queryRewriteEnabled(), requestedLevel);
        Effective effective = new Effective(view.effective().queryRewriteEnabled(),
                view.effective().thinkingLevel());
        return new Resolved(requested, effective, view.version(),
                fingerprint(requested, effective, view.version()));
    }

    public static String versionFor(String optionsVersion, String generationModel, int promptVersion,
            String profile) {
        return optionsVersion + ":" + generationModel + ":prompt-" + promptVersion + ":" + digest(profile);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    private static String lengthPrefixed(String value) {
        String safe = value == null ? "" : value;
        return safe.length() + ":" + safe;
    }
}
