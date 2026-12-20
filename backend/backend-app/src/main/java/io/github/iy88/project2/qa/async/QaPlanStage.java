package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.generation.GenerationStageFingerprints;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalPlan;
import io.github.iy88.project2.qa.rag.RetrievalPlanParser;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Executes the asynchronous PLAN stage with bounded model time/tokens and persisted reuse. */
final class QaPlanStage {
    static final String PLAN_DEADLINE_REACHED = "PLAN_DEADLINE_REACHED";

    private final QaStageGuard guard;
    private final QaStageResults results;
    private final QaModelCallGateway gateway;
    private final QaGenerationBridgeSettings settings;
    private final Clock clock;
    private final GenerationStageResultCodec resultCodec;

    QaPlanStage(QaStageGuard guard, QaStageResults results, QaModelCallGateway gateway,
            QaGenerationBridgeSettings settings, Clock clock, GenerationStageResultCodec resultCodec) {
        this.guard = Objects.requireNonNull(guard);
        this.results = Objects.requireNonNull(results);
        this.gateway = Objects.requireNonNull(gateway);
        this.settings = Objects.requireNonNull(settings);
        this.clock = Objects.requireNonNull(clock);
        this.resultCodec = Objects.requireNonNull(resultCodec);
    }

    QaStageOutcome execute(QaStageClaim claim, QaPorts.FrozenPath path, GenerationWorkContext context,
            Instant deadline, QaPorts.DependencySet dependencies, QaPorts.ProbeStamp stamp) {
        String question = RagPipeline.currentQuestion(path);
        String fingerprint = QaStageSupport.planFingerprint(claim, path, settings);
        if (!path.effectiveQueryRewriteEnabled()) {
            return success(fingerprint, fallback(fingerprint, question, "QUERY_REWRITE_DISABLED"));
        }
        Optional<QaStageResults.PersistedPlan> existing = results.findSucceededPlan(claim, fingerprint);
        if (existing.isPresent()) {
            return success(fingerprint, existing.get().plan());
        }
        if (question.isBlank()) {
            return success(fingerprint, fallback(fingerprint, question, "PLAN_NO_QUESTION"));
        }
        QaPlanPrompt.Built prompt = QaPlanPrompt.build(path, question, settings);
        if (prompt == null) {
            return success(fingerprint, fallback(fingerprint, question, "PLAN_INPUT_LIMIT"));
        }
        Instant planDeadline = planDeadline(deadline);
        if (!clock.instant().isBefore(planDeadline)) {
            return success(fingerprint, fallback(fingerprint, question, "PLAN_TIMEOUT"));
        }
        guard.checkDeadline(deadline);
        try {
            String output = gateway.plan(context, prompt.messages(), prompt.inputTokens(),
                    settings.planSettings().maxOutputTokens(), planDeadline,
                    () -> beforeProvider(claim, dependencies, stamp, planDeadline, deadline));
            guard.checkDeadline(deadline);
            if (!clock.instant().isBefore(planDeadline)) {
                return success(fingerprint, fallback(fingerprint, question, "PLAN_TIMEOUT"));
            }
            RetrievalPlanParser.Parsed parsed = RetrievalPlanParser.parse(output, question,
                    settings.planSettings().maxSubqueries());
            RetrievalPlan plan = new RetrievalPlan(fingerprint, parsed.queries(), parsed.fallback(),
                    parsed.fallbackReason());
            return success(fingerprint, plan);
        } catch (GenerationWorkFailure failure) {
            if (!fallbackAllowed(failure.failureCode())) {
                throw failure;
            }
            return success(fingerprint, fallback(fingerprint, question, failure.failureCode()));
        }
    }

    private void beforeProvider(QaStageClaim claim, QaPorts.DependencySet dependencies,
            QaPorts.ProbeStamp stamp, Instant planDeadline, Instant deadline) {
        guard.lockAndValidate(claim, dependencies, stamp);
        guard.checkDeadline(deadline);
        if (!clock.instant().isBefore(planDeadline)) {
            throw new GenerationWorkFailure(PLAN_DEADLINE_REACHED, false);
        }
    }

    private Instant planDeadline(Instant deadline) {
        Instant limit = clock.instant().plusMillis(settings.planSettings().timeoutMillis());
        return limit.isBefore(deadline) ? limit : deadline;
    }

    private static boolean fallbackAllowed(String code) {
        if (code == null || code.isBlank()) {
            return false;
        }
        if (code.startsWith("QA_") || code.startsWith("RAG_") || code.startsWith("MODEL_BUDGET_")
                || code.startsWith("MODEL_AUTHORIZATION") || code.startsWith("MODEL_DISPATCH")
                || code.equals("STALE_EXECUTION") || code.equals("MODEL_CALL_ALREADY_PREPARED")
                || code.endsWith("_RESULT_UNKNOWN") || code.endsWith("_AUTHENTICATION")
                || code.endsWith("_INTERRUPTED") || code.contains("LIMITER_UNAVAILABLE")
                || code.contains("PERMIT_INVALID")) {
            return false;
        }
        return true;
    }

    private static RetrievalPlan fallback(String fingerprint, String question, String reason) {
        List<RetrievalPlan.QueryPlan> queries = new ArrayList<>();
        if (question != null && !question.isBlank()) {
            queries.add(new RetrievalPlan.QueryPlan(question));
        }
        return new RetrievalPlan(fingerprint, queries, true, reason);
    }

    private QaStageOutcome success(String fingerprint, RetrievalPlan plan) {
        String payload = resultCodec.encodePlan(plan);
        return QaStageOutcome.succeeded(fingerprint, fingerprint, payload);
    }
}
