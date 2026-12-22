package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.contracts.course.ModelBudgetPort.ReleaseBasis;
import io.github.iy88.project2.contracts.course.ModelBudgetPort.ReleaseKind;
import io.github.iy88.project2.contracts.course.ModelBudgetPort.Usage;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/** Cumulative provider counters are checked under the original reservation lock. */
record QuotaProgress(long sequence, Usage usage) {
    private static final Set<String> PRE_SEND = Set.of("PRE_SEND", "SEND_WINDOW_EXPIRED", "TRANSPORT_REJECTED",
            "TIMEOUT_BEFORE_DISPATCH", "INTERRUPTED_BEFORE_DISPATCH", "PRE_SEND_CANCELLED");
    private static final Set<String> EMBEDDING_TERMINALS = Set.of("MISSING_USAGE_UNKNOWN", "EMBEDDING_TIMEOUT",
            "EMBEDDING_RESULT_UNKNOWN", "EMBEDDING_INTERRUPTED", "PROVIDER_FAILURE_UNKNOWN_USAGE");

    static QuotaProgress read(ResultSet row) throws SQLException {
        return new QuotaProgress(row.getLong("progress_seq"), new Usage(
                row.getObject("progress_input", Long.class), row.getObject("progress_output", Long.class),
                row.getObject("progress_total", Long.class), row.getObject("progress_image", Long.class),
                row.getObject("progress_queries", Long.class), row.getObject("progress_documents", Long.class),
                row.getObject("progress_cache_hit", Long.class)));
    }

    boolean reported() {
        return sequence >= 0;
    }

    boolean advances(long next, Usage cumulative) {
        return next > sequence && cumulative != null
                && retained(usage.tokensIn(), cumulative.tokensIn())
                && retained(usage.tokensOut(), cumulative.tokensOut())
                && retained(usage.totalTokens(), cumulative.totalTokens())
                && retained(usage.imageInputTokens(), cumulative.imageInputTokens())
                && retained(usage.rerankQueryUnits(), cumulative.rerankQueryUnits())
                && retained(usage.rerankDocumentUnits(), cumulative.rerankDocumentUnits())
                && retained(usage.cacheHitTokens(), cumulative.cacheHitTokens());
    }

    private static boolean retained(Long previous, Long next) {
        return previous == null || next != null && next >= previous;
    }

    static boolean replace(JdbcTemplate jdbc, UUID attempt, long next, BigDecimal cost, Usage usage) {
        return jdbc.update("""
                UPDATE public.account_llm_budget_reservation SET reserved_cost = ?, progress_seq = ?,
                    progress_input = ?, progress_output = ?, progress_total = ?, progress_image = ?,
                    progress_queries = ?, progress_documents = ?, progress_cache_hit = ?
                WHERE attempt_id = ? AND progress_seq < ? AND (progress_seq < 0 OR reserved_cost <= ?)
                """, cost, next, usage.tokensIn(), usage.tokensOut(), usage.totalTokens(), usage.imageInputTokens(),
                usage.rerankQueryUnits(), usage.rerankDocumentUnits(), usage.cacheHitTokens(), attempt, next, cost) == 1;
    }

    // The attempt owner verifies dispatch facts and enters the terminal transaction before calling us.
    static boolean unknownTerminal(ReleaseBasis basis, boolean joinedTransaction, String operation) {
        String proof = basis.proofRef();
        if (proof == null || proof.isBlank()) {
            throw new IllegalArgumentException("Release evidence is required");
        }
        if (basis.kind() == ReleaseKind.RECOVERY_FAILURE) {
            if (!joinedTransaction) {
                throw new IllegalStateException("Recovery must join the attempt terminal transaction");
            }
            return true;
        }
        if ("NO_CREDIBLE_USAGE".equals(proof) && joinedTransaction && "EMBEDDING".equals(operation)
                && EMBEDDING_TERMINALS.contains(basis.reason())) {
            return true;
        }
        if ("PROVIDER_NOT_SENT".equals(proof) || "PROVIDER_NO_CHARGE".equals(proof)
                || PRE_SEND.contains(proof) && "PRE_SEND_CANCELLED".equals(basis.reason())) {
            return false;
        }
        throw new IllegalArgumentException("Expected evidence of no dispatch or no charge");
    }
}
