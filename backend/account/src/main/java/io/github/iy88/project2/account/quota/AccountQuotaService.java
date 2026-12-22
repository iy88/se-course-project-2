package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL owner of the student/teacher LLM budget policy, rolling windows, reservations and
 * reset generations. Native JDBC is used because authorization and settlement require explicit
 * PostgreSQL row locks, conditional arithmetic updates and locked-clock checks in one short
 * transaction across application instances.
 */
public class AccountQuotaService implements ModelBudgetPort {
    private static final Logger LOG = LoggerFactory.getLogger(AccountQuotaService.class);
    private static final BigDecimal ZERO = new BigDecimal("0.000000");
    private static final String POLICY_SELECT = """
            SELECT p.seven_day_cost_limit, p.five_hour_cost_limit, p.cost_unit, p.pricing_version,
                   p.config_revision, p.global_reset_epoch, p.updated_by, p.updated_at
            FROM public.llm_quota_policy p
            WHERE p.singleton
            """;
    private static final String STATE_SELECT = """
            SELECT account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                   seven_day_window_id, five_hour_window_id, last_used_at, row_version
            FROM public.account_llm_quota_state WHERE account_id = ?
            """;
    private static final String WINDOW_SELECT = """
            SELECT window_id, account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                   window_type, window_start, window_end, cost_limit, reserved_cost, settled_cost
            FROM public.account_llm_quota_window
            """;
    private static final String RESERVATION_SELECT = """
            SELECT attempt_id, reservation_id, account_id, policy_revision, global_reset_epoch,
                   account_reset_epoch, pricing_version, seven_day_window_id, five_hour_window_id,
                   budget_mode, provider, model_id, operation, stage, estimated_cost, reserved_cost,
                   settled_cost, released_cost, reservation_status, authorized_at, send_before,
                   provider_request_id, usage_state, settled_at, released_at,
                   input_credit_rate, output_credit_rate, cache_hit_credit_rate, progress_seq,
                   progress_input, progress_output, progress_total, progress_image,
                   progress_queries, progress_documents, progress_cache_hit
            FROM public.account_llm_budget_reservation
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Supplier<Instant> time;
    private final Function<AuthorizationRequest, ModelCosting.Rates> tokenRates;

    public AccountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this(jdbc, transactions, AccountQuotaService::defaultTokenRates);
    }

    public AccountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            Function<AuthorizationRequest, ModelCosting.Rates> tokenRates) {
        this(jdbc, transactions, tokenRates, () -> required(jdbc.queryForObject(
                "SELECT clock_timestamp()", (row, index) -> row.getTimestamp(1).toInstant())));
    }

    public AccountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions, Clock clock) {
        this(jdbc, transactions, AccountQuotaService::defaultTokenRates, Objects.requireNonNull(clock)::instant);
    }

    private AccountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            Function<AuthorizationRequest, ModelCosting.Rates> tokenRates, Supplier<Instant> time) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transactions = new TransactionTemplate(Objects.requireNonNull(transactions));
        this.time = time;
        this.tokenRates = Objects.requireNonNull(tokenRates);
    }

    // ---- policy lifecycle and reset ---------------------------------------------------------

    public QuotaPolicy bootstrapPolicy(QuotaPolicySettings settings) {
        Objects.requireNonNull(settings);
        return required(transactions.execute(status -> {
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('project2.account.llm-quota-bootstrap', 0))",
                    row -> null);
            Optional<QuotaPolicy> existing = lockPolicy("UPDATE");
            if (existing.isPresent()) {
                logDatabasePolicyRetention(existing.get(), settings);
                return existing.get();
            }
            Instant now = time.get();
            int inserted = jdbc.update("""
                    INSERT INTO public.llm_quota_policy
                    (singleton, seven_day_cost_limit, five_hour_cost_limit, cost_unit, pricing_version,
                     config_revision, global_reset_epoch, updated_at)
                    VALUES (true, ?, ?, ?, ?, 1, 1, ?)
                    ON CONFLICT (singleton) DO NOTHING
                    """, settings.sevenDayCostLimit(), settings.fiveHourCostLimit(), QuotaPolicySettings.CREDIT_UNIT,
                    settings.pricingVersion(), Timestamp.from(now));
            QuotaPolicy policy = lockPolicy("UPDATE")
                    .orElseThrow(() -> new IllegalStateException("LLM quota policy initialization failed"));
            if (inserted == 1) {
                jdbc.update("""
                        INSERT INTO public.llm_quota_policy_change
                        (change_id, change_source, previous_config_revision, new_config_revision,
                         previous_global_reset_epoch, new_global_reset_epoch, previous_seven_day_cost_limit,
                         new_seven_day_cost_limit, previous_five_hour_cost_limit, new_five_hour_cost_limit,
                         previous_pricing_version, new_pricing_version, reason, actor_id, occurred_at)
                        VALUES (?, 'BOOTSTRAP_ENV', 0, ?, 0, ?, NULL, ?, NULL, ?, NULL, ?,
                                'Initial policy from environment', NULL, ?)
                        """, UUID.randomUUID(), policy.configRevision(), policy.globalResetEpoch(),
                        policy.sevenDayCostLimit(), policy.fiveHourCostLimit(), policy.pricingVersion(),
                        Timestamp.from(now));
            } else {
                logDatabasePolicyRetention(policy, settings);
            }
            return policy;
        }));
    }

    public Optional<QuotaPolicy> currentPolicy() {
        return jdbc.query(POLICY_SELECT, AccountQuotaService::mapPolicy).stream().findFirst();
    }

    public QuotaPolicy updatePolicy(QuotaPolicySettings settings, long expectedRevision, UUID actorId, String reason) {
        Objects.requireNonNull(settings);
        if (expectedRevision < 1 || reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A current policy revision and reason are required");
        }
        return required(transactions.execute(status -> {
            QuotaPolicy current = lockPolicy("UPDATE")
                    .orElseThrow(() -> new IllegalStateException("LLM quota policy is not initialized"));
            if (current.configRevision() != expectedRevision) {
                throw new IllegalStateException("QUOTA_POLICY_REVISION_CONFLICT");
            }
            Instant now = time.get();
            long nextRevision = current.configRevision() + 1;
            long nextGlobal = current.globalResetEpoch() + 1;
            jdbc.update("""
                    UPDATE public.llm_quota_policy
                    SET seven_day_cost_limit = ?, five_hour_cost_limit = ?, pricing_version = ?,
                        config_revision = ?, global_reset_epoch = ?, updated_by = ?, updated_at = ?
                    WHERE singleton
                    """, settings.sevenDayCostLimit(), settings.fiveHourCostLimit(), settings.pricingVersion(),
                    nextRevision, nextGlobal, actorId, Timestamp.from(now));
            jdbc.update("""
                    INSERT INTO public.llm_quota_policy_change
                    (change_id, change_source, previous_config_revision, new_config_revision,
                     previous_global_reset_epoch, new_global_reset_epoch, previous_seven_day_cost_limit,
                     new_seven_day_cost_limit, previous_five_hour_cost_limit, new_five_hour_cost_limit,
                     previous_pricing_version, new_pricing_version, reason, actor_id, occurred_at)
                    VALUES (?, 'ADMIN_POLICY', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), current.configRevision(), nextRevision, current.globalResetEpoch(),
                    nextGlobal, current.sevenDayCostLimit(), settings.sevenDayCostLimit(),
                    current.fiveHourCostLimit(), settings.fiveHourCostLimit(), current.pricingVersion(),
                    settings.pricingVersion(), reason, actorId, Timestamp.from(now));
            jdbc.update("""
                    INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, actor_id, reason, occurred_at)
                    VALUES (?, 'POLICY', NULL, ?, ?, NULL, NULL, ?, ?, ?)
                    """, UUID.randomUUID(), current.globalResetEpoch(), nextGlobal, actorId, reason,
                    Timestamp.from(now));
            return new QuotaPolicy(settings.sevenDayCostLimit(), settings.fiveHourCostLimit(),
                    QuotaPolicySettings.CREDIT_UNIT, settings.pricingVersion(), nextRevision, nextGlobal,
                    actorId, now);
        }));
    }

    public long resetAll(UUID actorId, String reason) {
        return resetAll(actorId, reason, UUID.randomUUID());
    }

    long resetAll(UUID actorId, String reason, UUID resetId) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A reset reason is required");
        }
        return required(transactions.execute(status -> {
            QuotaPolicy current = lockPolicy("UPDATE")
                    .orElseThrow(() -> new IllegalStateException("LLM quota policy is not initialized"));
            Instant now = time.get();
            long nextGlobal = current.globalResetEpoch() + 1;
            jdbc.update("""
                    UPDATE public.llm_quota_policy
                    SET global_reset_epoch = ?, updated_by = ?, updated_at = ?
                    WHERE singleton
                    """, nextGlobal, actorId, Timestamp.from(now));
            jdbc.update("""
                    INSERT INTO public.llm_quota_policy_change
                    (change_id, change_source, previous_config_revision, new_config_revision,
                     previous_global_reset_epoch, new_global_reset_epoch, previous_seven_day_cost_limit,
                     new_seven_day_cost_limit, previous_five_hour_cost_limit, new_five_hour_cost_limit,
                     previous_pricing_version, new_pricing_version, reason, actor_id, occurred_at)
                    VALUES (?, 'RESET_ALL', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), current.configRevision(), current.configRevision(),
                    current.globalResetEpoch(), nextGlobal, current.sevenDayCostLimit(),
                    current.sevenDayCostLimit(), current.fiveHourCostLimit(), current.fiveHourCostLimit(),
                    current.pricingVersion(), current.pricingVersion(), reason, actorId, Timestamp.from(now));
            jdbc.update("""
                    INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, actor_id, reason, occurred_at)
                    VALUES (?, 'ALL', NULL, ?, ?, NULL, NULL, ?, ?, ?)
                    """, resetId, current.globalResetEpoch(), nextGlobal, actorId, reason,
                    Timestamp.from(now));
            return nextGlobal;
        }));
    }

    public int resetAccounts(List<UUID> accountIds, UUID actorId, String reason) {
        return resetAccounts(accountIds, actorId, reason, UUID.randomUUID());
    }

    int resetAccounts(List<UUID> accountIds, UUID actorId, String reason, UUID batchId) {
        if (accountIds == null || accountIds.isEmpty() || accountIds.size() > 100 || reason == null
                || reason.isBlank()) {
            throw new IllegalArgumentException("A selected reset requires 1-100 accounts and a reason");
        }
        List<UUID> sorted = accountIds.stream().distinct().sorted(java.util.Comparator.comparing(UUID::toString)).toList();
        return required(transactions.execute(status -> {
            QuotaPolicy policy = lockPolicy("SHARE")
                    .orElseThrow(() -> new IllegalStateException("LLM quota policy is not initialized"));
            Instant now = time.get();
            for (UUID accountId : sorted) {
                Integer exists = jdbc.queryForObject("SELECT count(*) FROM public.account WHERE id = ? AND role <> 'ADMIN'",
                        Integer.class, accountId);
                if (exists == null || exists == 0) {
                    throw new AccountLifecycleFailure(409, "ACCOUNT_SELECTION_STALE", "Refresh the account list.");
                }
                StateRow state = lockState(accountId, policy.configRevision(), policy.globalResetEpoch());
                long nextAccountEpoch = state.accountResetEpoch() + 1;
                jdbc.update("""
                        UPDATE public.account_llm_quota_state
                        SET policy_revision = ?, global_reset_epoch = ?, account_reset_epoch = ?,
                            seven_day_window_id = NULL, last_used_at = NULL,
                            five_hour_window_id = NULL, row_version = row_version + 1
                        WHERE account_id = ?
                        """, policy.configRevision(), policy.globalResetEpoch(), nextAccountEpoch, accountId);
                jdbc.update("""
                        INSERT INTO public.account_llm_quota_reset_event
                        (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                         old_account_reset_epoch, new_account_reset_epoch, actor_id, reason, occurred_at, batch_id)
                        VALUES (?, 'SELECTED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, UUID.randomUUID(), accountId, policy.globalResetEpoch(), policy.globalResetEpoch(),
                        state.accountResetEpoch(), nextAccountEpoch, actorId, reason, Timestamp.from(now), batchId);
            }
            return sorted.size();
        }));
    }

    // ---- COM-COST authorization, settlement and release ------------------------------------

    @Override
    public Decision authorize(AuthorizationRequest request) {
        Objects.requireNonNull(request);
        return required(transactions.execute(status -> authorizeInTx(request)));
    }

    public Decision authorizeInTx(AuthorizationRequest request) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Budget authorization requires a transaction");
        }
        Optional<QuotaPolicy> policyRow = lockPolicy("SHARE");
        Actor actor = request.actor();
        if (actor.type() == ActorType.SYSTEM || actor.type() == ActorType.ANONYMOUS) {
            return new Authorized(exemptAuthorization(request, BudgetMode.SYSTEM_EXEMPT, null, policyRow));
        }
        AccountRole role = accountRole(actor.accountId());
        if (role == null || !"ENABLED".equals(role.accountStatus())) {
            throw new IllegalStateException("Budget account is unavailable");
        }
        if ("ADMIN".equals(role.role())) {
            return new Authorized(exemptAuthorization(request, BudgetMode.ADMIN_EXEMPT, actor.accountId(),
                    policyRow));
        }
        if (!"STUDENT".equals(role.role()) && !"TEACHER".equals(role.role())) {
            throw new IllegalStateException("Budget account role is invalid");
        }
        QuotaPolicy policy = policyRow.orElseThrow(
                () -> new IllegalStateException("LLM quota policy is not initialized"));
        StateRow state = currentAuthorizationState(actor.accountId(), policy);
        Instant now = time.get();
        Instant sendBefore = effectiveSendBefore(request);
        if (sendBefore != null && !now.isBefore(sendBefore)) {
            throw new IllegalStateException("Embedding send window expired before budget authorization");
        }
        if (findReservation(request.attemptId()) != null) {
            return new AlreadyAuthorized(request.attemptId());
        }
        WindowRow weekly = activeWindow(state.sevenDayWindowId(), state, WindowType.SEVEN_DAY, now);
        WindowRow fiveHour = activeWindow(state.fiveHourWindowId(), state, WindowType.FIVE_HOUR, now);
        Denied denial = checkWindows(policy, weekly, fiveHour, now);
        if (denial != null) {
            return denial;
        }
        return reserve(request, policy, state, weekly, fiveHour, now, sendBefore);
    }

    private StateRow currentAuthorizationState(UUID accountId, QuotaPolicy policy) {
        StateRow state = lockState(accountId, policy.configRevision(), policy.globalResetEpoch());
        if (state.policyRevision() != policy.configRevision()
                || state.globalResetEpoch() != policy.globalResetEpoch()) {
            long nextRow = state.rowVersion() + 1;
            jdbc.update("""
                    UPDATE public.account_llm_quota_state
                    SET policy_revision = ?, global_reset_epoch = ?, seven_day_window_id = NULL,
                        five_hour_window_id = NULL, row_version = ?
                    WHERE account_id = ?
                    """, policy.configRevision(), policy.globalResetEpoch(), nextRow, accountId);
            state = new StateRow(accountId, policy.configRevision(), policy.globalResetEpoch(),
                    state.accountResetEpoch(), null, null, state.lastUsedAt(), nextRow);
        }
        return state;
    }

    private static Denied checkWindows(QuotaPolicy policy, WindowRow weekly, WindowRow fiveHour, Instant now) {
        BigDecimal weeklyBalance = balance(policy.sevenDayCostLimit(), weekly);
        BigDecimal fiveHourBalance = balance(policy.fiveHourCostLimit(), fiveHour);
        Set<WindowType> exhausted = EnumSet.noneOf(WindowType.class);
        Instant retryAt = null;
        if (weeklyBalance.signum() <= 0) {
            exhausted.add(WindowType.SEVEN_DAY);
            retryAt = later(retryAt, weekly == null ? null : weekly.end());
        }
        if (fiveHourBalance.signum() <= 0) {
            exhausted.add(WindowType.FIVE_HOUR);
            retryAt = later(retryAt, fiveHour == null ? null : fiveHour.end());
        }
        if (!exhausted.isEmpty()) {
            return new Denied(DenialReason.BUDGET_EXCEEDED, exhausted, retryAt, retryAfterSeconds(now, retryAt));
        }
        Set<WindowType> blocked = EnumSet.noneOf(WindowType.class);
        if (weekly != null && weekly.reservedCost().compareTo(weeklyBalance) >= 0) {
            blocked.add(WindowType.SEVEN_DAY);
        }
        if (fiveHour != null && fiveHour.reservedCost().compareTo(fiveHourBalance) >= 0) {
            blocked.add(WindowType.FIVE_HOUR);
        }
        if (!blocked.isEmpty()) {
            return new Denied(DenialReason.BUDGET_CONCURRENCY_LIMITED, blocked, null, null);
        }
        return null;
    }

    private Decision reserve(AuthorizationRequest request, QuotaPolicy policy, StateRow state,
            WindowRow weekly, WindowRow fiveHour, Instant now, Instant sendBefore) {
        Actor actor = request.actor();
        if (weekly == null) {
            weekly = createWindow(actor.accountId(), state, WindowType.SEVEN_DAY, now, Duration.ofDays(7),
                    policy.sevenDayCostLimit());
        }
        if (fiveHour == null) {
            fiveHour = createWindow(actor.accountId(), state, WindowType.FIVE_HOUR, now, Duration.ofHours(5),
                    policy.fiveHourCostLimit());
        }
        ModelCosting.Rates rates = tokenRates.apply(request);
        BigDecimal estimatedCost = estimateCost(request, rates);
        BigDecimal nextWeeklyReserved = weekly.reservedCost().add(estimatedCost);
        BigDecimal nextFiveReserved = fiveHour.reservedCost().add(estimatedCost);
        jdbc.update("""
                UPDATE public.account_llm_quota_window
                SET reserved_cost = reserved_cost + ? WHERE window_id = ?
                """, estimatedCost, weekly.windowId());
        jdbc.update("""
                UPDATE public.account_llm_quota_window
                SET reserved_cost = reserved_cost + ? WHERE window_id = ?
                """, estimatedCost, fiveHour.windowId());
        UUID reservationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.account_llm_budget_reservation
                (attempt_id, reservation_id, account_id, policy_revision, global_reset_epoch,
                 account_reset_epoch, pricing_version, seven_day_window_id, five_hour_window_id,
                 budget_mode, provider, model_id, operation, stage, estimated_cost, reserved_cost,
                 settled_cost, released_cost, reservation_status, authorized_at, send_before,
                 input_credit_rate, output_credit_rate, cache_hit_credit_rate)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'STUDENT_OR_TEACHER', ?, ?, ?, ?, ?, ?, ?, ?, 'RESERVED', ?, ?, ?, ?, ?)
                """, request.attemptId(), reservationId, actor.accountId(), policy.configRevision(),
                policy.globalResetEpoch(), state.accountResetEpoch(), policy.pricingVersion(),
                weekly.windowId(), fiveHour.windowId(), request.provider(), request.model(),
                request.operation().name(), request.purpose().name(), estimatedCost, estimatedCost, ZERO, ZERO,
                Timestamp.from(now), sendBefore == null ? null : Timestamp.from(sendBefore),
                rates.input(), rates.output(), rates.cacheHit());
        jdbc.update("""
                UPDATE public.account_llm_quota_state
                SET seven_day_window_id = ?, five_hour_window_id = ?, last_used_at = ?,
                    row_version = row_version + 1
                WHERE account_id = ?
                """, weekly.windowId(), fiveHour.windowId(), Timestamp.from(now), actor.accountId());
        Window weeklyView = new Window(WindowType.SEVEN_DAY, weekly.windowId(), weekly.start(), weekly.end(),
                weekly.costLimit(), nextWeeklyReserved, weekly.settledCost());
        Window fiveView = new Window(WindowType.FIVE_HOUR, fiveHour.windowId(), fiveHour.start(), fiveHour.end(),
                fiveHour.costLimit(), nextFiveReserved, fiveHour.settledCost());
        return new Authorized(new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER, false,
                actor.accountId(), policy.pricingVersion(), reservationId, policy.configRevision(),
                policy.globalResetEpoch(), state.accountResetEpoch(), weeklyView, fiveView, estimatedCost, now,
                sendBefore, rates));
    }

    @Override
    public void updateInFlightUsage(UUID attemptId, long progressSeq, Usage usage) {
        transactions.executeWithoutResult(status -> {
            ReservationRow initial = findReservation(attemptId);
            if (initial == null || progressSeq < 0) {
                return;
            }
            QuotaPolicy policy = lockPolicy("SHARE").orElseThrow();
            StateRow state = lockState(initial.accountId(), initial.policyRevision(), initial.globalResetEpoch());
            ReservationRow locked = lockReservation(attemptId);
            if (locked == null || !"RESERVED".equals(locked.reservationStatus())
                    || !currentGeneration(policy, state, locked) || !locked.progress().advances(progressSeq, usage)) {
                return;
            }
            BigDecimal cost = locked.tokenCreditRates().cost(usage);
            if (cost == null || cost.signum() < 0) {
                return;
            }
            if (QuotaProgress.replace(jdbc, attemptId, progressSeq, cost, usage)) {
                jdbc.update("""
                        UPDATE public.account_llm_quota_window SET reserved_cost = reserved_cost + ?
                        WHERE window_id IN (?, ?)
                        """, cost.subtract(locked.reservedCost()), locked.sevenDayWindowId(), locked.fiveHourWindowId());
            }
        });
    }

    @Override
    public UsageRecord settle(Settlement settlement) {
        Objects.requireNonNull(settlement);
        return transactions.execute(status -> settleInTransaction(settlement));
    }

    private UsageRecord settleInTransaction(Settlement settlement) {
        ReservationRow snapshot = findReservation(settlement.attemptId());
        if (snapshot == null) {
            return null;
        }
        QuotaPolicy policy = lockPolicy("SHARE").orElseThrow();
        StateRow state = lockState(snapshot.accountId(), snapshot.policyRevision(), snapshot.globalResetEpoch());
        ReservationRow reservation = lockReservation(settlement.attemptId());
        if (reservation == null) {
            return null;
        }
        if (!"RESERVED".equals(reservation.reservationStatus())) {
            return usageRecord(reservation);
        }
        return settleLocked(reservation, settlement, currentGeneration(policy, state, reservation));
    }

    private UsageRecord settleLocked(ReservationRow reservation, Settlement settlement, boolean currentGeneration) {
        Map<UUID, WindowRow> windows = windowsForUpdate(reservation);
        Instant now = time.get();
        BigDecimal actualCost = settlement.state() == SettlementState.UNKNOWN ? null
                : reservation.tokenCreditRates().cost(settlement.usage());
        if (actualCost == null && reservation.progress().reported()) {
            settlement = new Settlement(reservation.attemptId(), null, reservation.progress().usage(),
                    SettlementState.PARTIAL, settlement.providerRequestId(), settlement.outcome());
            actualCost = reservation.tokenCreditRates().cost(settlement.usage());
        }
        if (actualCost == null || actualCost.signum() < 0) {
            return releaseLocked(reservation, windows, now, true, settlement.providerRequestId(), currentGeneration);
        }
        WindowRow weekly = requiredWindow(windows, reservation.sevenDayWindowId());
        WindowRow fiveHour = requiredWindow(windows, reservation.fiveHourWindowId());
        BigDecimal releaseAmount = reservation.reservedCost();
        BigDecimal fiveRemaining = fiveHour.costLimit().subtract(fiveHour.settledCost()).max(ZERO);
        BigDecimal fiveCharge = now.isBefore(fiveHour.end()) ? actualCost : actualCost.min(fiveRemaining);
        BigDecimal weeklyCharge = actualCost;
        updateWindowAfterReservation(weekly.windowId(), releaseAmount, weeklyCharge);
        updateWindowAfterReservation(fiveHour.windowId(), releaseAmount, fiveCharge);
        BigDecimal releasedCost = releaseAmount.subtract(actualCost).max(ZERO);
        jdbc.update("""
                UPDATE public.account_llm_budget_reservation
                SET reserved_cost = ?, settled_cost = ?, released_cost = ?, reservation_status = 'SETTLED',
                    provider_request_id = ?, usage_state = ?, settled_at = ?
                WHERE attempt_id = ?
                """, ZERO, actualCost, releasedCost, settlement.providerRequestId(),
                settlement.state().name(), Timestamp.from(now), settlement.attemptId());
        recordUsage(weekly.windowId(), reservation, settlement.usage(), weeklyCharge,
                settlement.state() != SettlementState.ACTUAL);
        recordUsage(fiveHour.windowId(), reservation, settlement.usage(), fiveCharge,
                settlement.state() != SettlementState.ACTUAL);
        if (currentGeneration) {
            touchState(reservation.accountId(), now);
        }
        ReservationRow settled = lockReservation(settlement.attemptId());
        return settled == null ? null : usageRecord(settled);
    }

    @Override
    public void release(UUID attemptId, ReleaseBasis basis) {
        if (attemptId == null || basis == null) {
            throw new IllegalArgumentException("A budget release requires an attempt and basis");
        }
        boolean joined = TransactionSynchronizationManager.isActualTransactionActive();
        transactions.executeWithoutResult(status -> releaseInTransaction(attemptId, basis, joined));
    }

    private void releaseInTransaction(UUID attemptId, ReleaseBasis basis, boolean joined) {
        ReservationRow snapshot = findReservation(attemptId);
        if (snapshot == null) {
            return;
        }
        QuotaPolicy policy = lockPolicy("SHARE").orElseThrow();
        StateRow state = lockState(snapshot.accountId(), snapshot.policyRevision(), snapshot.globalResetEpoch());
        ReservationRow reservation = lockReservation(attemptId);
        if (reservation == null || !"RESERVED".equals(reservation.reservationStatus())) {
            return;
        }
        boolean unknown = QuotaProgress.unknownTerminal(basis, joined, reservation.operation());
        boolean current = currentGeneration(policy, state, reservation);
        if (reservation.progress().reported()) {
            settleLocked(reservation, new Settlement(attemptId, null, reservation.progress().usage(),
                    SettlementState.PARTIAL), current);
            return;
        }
        releaseLocked(reservation, windowsForUpdate(reservation), time.get(), unknown, null, current);
    }

    private UsageRecord releaseLocked(ReservationRow reservation, Map<UUID, WindowRow> windows, Instant now,
            boolean unknown, String providerRequestId, boolean currentGeneration) {
        WindowRow weekly = requiredWindow(windows, reservation.sevenDayWindowId());
        WindowRow fiveHour = requiredWindow(windows, reservation.fiveHourWindowId());
        BigDecimal releaseAmount = reservation.reservedCost();
        jdbc.update("""
                UPDATE public.account_llm_quota_window
                SET reserved_cost = GREATEST(reserved_cost - ?, ?) WHERE window_id = ?
                """, releaseAmount, ZERO, weekly.windowId());
        jdbc.update("""
                UPDATE public.account_llm_quota_window
                SET reserved_cost = GREATEST(reserved_cost - ?, ?) WHERE window_id = ?
                """, releaseAmount, ZERO, fiveHour.windowId());
        jdbc.update("""
                UPDATE public.account_llm_budget_reservation
                SET reserved_cost = ?, settled_cost = ?, released_cost = ?, reservation_status = 'RELEASED',
                    provider_request_id = COALESCE(?, provider_request_id), usage_state = ?, released_at = ?
                WHERE attempt_id = ?
                """, ZERO, ZERO, releaseAmount, providerRequestId, unknown ? "UNKNOWN" : null,
                Timestamp.from(now), reservation.attemptId());
        if (unknown) {
            recordUsage(weekly.windowId(), reservation, Usage.EMPTY, ZERO, true);
            recordUsage(fiveHour.windowId(), reservation, Usage.EMPTY, ZERO, true);
        }
        if (currentGeneration) {
            touchState(reservation.accountId(), now);
        }
        ReservationRow released = lockReservation(reservation.attemptId());
        return released == null ? null : usageRecord(released);
    }

    private static boolean currentGeneration(QuotaPolicy policy, StateRow state, ReservationRow reservation) {
        return policy.configRevision() == reservation.policyRevision()
                && policy.globalResetEpoch() == reservation.globalResetEpoch()
                && state.accountResetEpoch() == reservation.accountResetEpoch();
    }

    // ---- locking and mapping ----------------------------------------------------------------

    Optional<QuotaPolicy> lockPolicy(String mode) {
        String suffix = "UPDATE".equals(mode) ? " FOR UPDATE" : " FOR SHARE";
        return jdbc.query(POLICY_SELECT + suffix + " OF p", AccountQuotaService::mapPolicy).stream().findFirst();
    }

    private StateRow lockState(UUID accountId, long policyRevision, long globalResetEpoch) {
        jdbc.update("""
                INSERT INTO public.account_llm_quota_state
                (account_id, policy_revision, global_reset_epoch, account_reset_epoch, row_version)
                VALUES (?, ?, ?, 1, 1)
                ON CONFLICT (account_id) DO NOTHING
                """, accountId, policyRevision, globalResetEpoch);
        List<StateRow> rows = jdbc.query(STATE_SELECT + " FOR UPDATE", AccountQuotaService::mapState,
                accountId);
        if (rows.isEmpty()) {
            throw new IllegalStateException("Account quota state is unavailable");
        }
        return rows.getFirst();
    }

    private WindowRow activeWindow(UUID windowId, StateRow state, WindowType expectedType, Instant now) {
        if (windowId == null) {
            return null;
        }
        List<WindowRow> rows = jdbc.query(WINDOW_SELECT + " WHERE window_id = ?",
                AccountQuotaService::mapWindow, windowId);
        if (rows.isEmpty()) {
            return null;
        }
        WindowRow window = rows.getFirst();
        boolean current = window.policyRevision() == state.policyRevision()
                && window.globalResetEpoch() == state.globalResetEpoch()
                && window.accountResetEpoch() == state.accountResetEpoch()
                && window.type() == expectedType;
        return current && !now.isBefore(window.start()) && now.isBefore(window.end()) ? window : null;
    }

    private WindowRow createWindow(UUID accountId, StateRow state, WindowType type, Instant start,
            Duration length, BigDecimal limit) {
        UUID id = UUID.randomUUID();
        Instant end = start.plus(length);
        jdbc.update("""
                INSERT INTO public.account_llm_quota_window
                (window_id, account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                 window_type, window_start, window_end, cost_limit, reserved_cost, settled_cost, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, accountId, state.policyRevision(), state.globalResetEpoch(), state.accountResetEpoch(),
                type.name(), Timestamp.from(start), Timestamp.from(end), limit, ZERO, ZERO,
                Timestamp.from(start));
        return new WindowRow(id, accountId, state.policyRevision(), state.globalResetEpoch(),
                state.accountResetEpoch(), type, start, end, limit, ZERO, ZERO);
    }

    private Map<UUID, WindowRow> windowsForUpdate(ReservationRow reservation) {
        List<WindowRow> rows = jdbc.query(WINDOW_SELECT
                + " WHERE window_id IN (?, ?) ORDER BY window_id FOR UPDATE", AccountQuotaService::mapWindow,
                reservation.sevenDayWindowId(), reservation.fiveHourWindowId());
        return rows.stream().collect(Collectors.toMap(WindowRow::windowId, Function.identity(),
                (left, right) -> left, java.util.LinkedHashMap::new));
    }

    private static WindowRow requiredWindow(Map<UUID, WindowRow> windows, UUID windowId) {
        WindowRow window = windows.get(windowId);
        if (window == null) {
            throw new IllegalStateException("Reserved quota window is missing");
        }
        return window;
    }

    private ReservationRow findReservation(UUID attemptId) {
        List<ReservationRow> rows = jdbc.query(RESERVATION_SELECT + " WHERE attempt_id = ?",
                AccountQuotaService::mapReservation, attemptId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private ReservationRow lockReservation(UUID attemptId) {
        List<ReservationRow> rows = jdbc.query(RESERVATION_SELECT + " WHERE attempt_id = ? FOR UPDATE",
                AccountQuotaService::mapReservation, attemptId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private AccountRole accountRole(UUID accountId) {
        List<AccountRole> rows = jdbc.query("""
                SELECT role, account_status FROM public.account WHERE id = ?
                """, (rs, rowNum) -> new AccountRole(rs.getString("role"), rs.getString("account_status")),
                accountId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void updateWindowAfterReservation(UUID windowId, BigDecimal releaseAmount, BigDecimal charge) {
        jdbc.update("""
                UPDATE public.account_llm_quota_window
                SET reserved_cost = GREATEST(reserved_cost - ?, ?), settled_cost = settled_cost + ?
                WHERE window_id = ?
                """, releaseAmount, ZERO, charge, windowId);
    }

    private void touchState(UUID accountId, Instant now) {
        jdbc.update("""
                UPDATE public.account_llm_quota_state
                SET last_used_at = CASE WHEN last_used_at IS NULL OR last_used_at < ? THEN ? ELSE last_used_at END
                WHERE account_id = ?
                """, Timestamp.from(now), Timestamp.from(now), accountId);
    }

    private void recordUsage(UUID windowId, ReservationRow reservation, Usage usage, BigDecimal chargedCost,
            boolean unknown) {
        Long embedding = null;
        if ("EMBEDDING".equals(reservation.operation())) {
            embedding = usage.totalTokens() == null ? usage.tokensIn() : usage.totalTokens();
        }
        jdbc.update("""
                INSERT INTO public.account_llm_quota_usage AS usage
                (window_id, stage, model_id, pricing_version, attempts, cost_points, tokens_in, tokens_out,
                 total_tokens, cached_input_tokens, embedding_tokens, image_input_tokens,
                 rerank_query_units, rerank_document_units,
                 unknown_count)
                VALUES (?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (window_id, stage, model_id, pricing_version) DO UPDATE SET
                    attempts = usage.attempts + 1,
                    cost_points = usage.cost_points + EXCLUDED.cost_points,
                    tokens_in = CASE WHEN EXCLUDED.tokens_in IS NULL THEN usage.tokens_in
                        ELSE coalesce(usage.tokens_in, 0) + EXCLUDED.tokens_in END,
                    tokens_out = CASE WHEN EXCLUDED.tokens_out IS NULL THEN usage.tokens_out
                        ELSE coalesce(usage.tokens_out, 0) + EXCLUDED.tokens_out END,
                    total_tokens = CASE WHEN EXCLUDED.total_tokens IS NULL THEN usage.total_tokens
                        ELSE coalesce(usage.total_tokens, 0) + EXCLUDED.total_tokens END,
                    embedding_tokens = CASE WHEN EXCLUDED.embedding_tokens IS NULL THEN usage.embedding_tokens
                        ELSE coalesce(usage.embedding_tokens, 0) + EXCLUDED.embedding_tokens END,
                    image_input_tokens = CASE WHEN EXCLUDED.image_input_tokens IS NULL THEN usage.image_input_tokens
                        ELSE coalesce(usage.image_input_tokens, 0) + EXCLUDED.image_input_tokens END,
                    rerank_query_units = CASE WHEN EXCLUDED.rerank_query_units IS NULL THEN usage.rerank_query_units
                        ELSE coalesce(usage.rerank_query_units, 0) + EXCLUDED.rerank_query_units END,
                    rerank_document_units = CASE WHEN EXCLUDED.rerank_document_units IS NULL THEN usage.rerank_document_units
                        ELSE coalesce(usage.rerank_document_units, 0) + EXCLUDED.rerank_document_units END,
                    cached_input_tokens = usage.cached_input_tokens + EXCLUDED.cached_input_tokens,
                    unknown_count = usage.unknown_count + EXCLUDED.unknown_count
                """, windowId, reservation.stage(), reservation.modelId(), reservation.pricingVersion(),
                chargedCost, usage.tokensIn(), usage.tokensOut(), usage.totalTokens(), value(usage.cacheHitTokens()),
                embedding, usage.imageInputTokens(), usage.rerankQueryUnits(), usage.rerankDocumentUnits(),
                unknown ? 1L : 0L);
    }

    private static long value(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal balance(BigDecimal limit, WindowRow window) {
        BigDecimal settled = window == null ? ZERO : window.settledCost();
        return limit.subtract(settled).max(ZERO);
    }

    private static Instant later(Instant left, Instant right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return right.isAfter(left) ? right : left;
    }

    private static Long retryAfterSeconds(Instant now, Instant retryAt) {
        if (retryAt == null) {
            return null;
        }
        long millis = Duration.between(now, retryAt).toMillis();
        return Math.max(1L, (millis + 999L) / 1000L);
    }

    private static ModelCosting.Rates defaultTokenRates(AuthorizationRequest request) {
        return request.operation() == ModelUsagePort.Operation.GENERATION
                ? ModelCosting.GENERATION : ModelCosting.INPUT_ONLY;
    }

    private static BigDecimal estimateCost(AuthorizationRequest request, ModelCosting.Rates rates) {
        if (request.estimatedTokens() > 0) {
            return rates.estimate(request.estimatedTokens());
        }
        BigDecimal cost = request.estimatedCost() == null ? ZERO : ModelCosting.normalizeCost(request.estimatedCost());
        return cost.signum() > 0 ? cost : ModelCosting.minimumPositiveCost();
    }

    private Authorization exemptAuthorization(AuthorizationRequest request, BudgetMode mode, UUID accountId,
            Optional<QuotaPolicy> policy) {
        String pricingVersion = policy.map(QuotaPolicy::pricingVersion)
                .orElseGet(() -> request.pricingVersion() == null || request.pricingVersion().isBlank()
                        ? "unpriced" : request.pricingVersion());
        ModelCosting.Rates rates = tokenRates.apply(request);
        BigDecimal estimatedCost = policy.isPresent() ? estimateCost(request, rates) : null;
        return new Authorization(request.attemptId(), mode, true, accountId, pricingVersion, null,
                policy.map(QuotaPolicy::configRevision).orElse(0L),
                policy.map(QuotaPolicy::globalResetEpoch).orElse(0L), 0L, null, null, estimatedCost,
                time.get(), effectiveSendBefore(request), rates);
    }

    private static Instant effectiveSendBefore(AuthorizationRequest request) {
        return earliest(earliest(request.sendBefore(), request.deadline()), request.providerPermitExpiresAt());
    }

    private static Instant earliest(Instant left, Instant right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return right.isBefore(left) ? right : left;
    }

    private void logDatabasePolicyRetention(QuotaPolicy policy, QuotaPolicySettings settings) {
        boolean same = policy.sevenDayCostLimit().compareTo(settings.sevenDayCostLimit()) == 0
                && policy.fiveHourCostLimit().compareTo(settings.fiveHourCostLimit()) == 0
                && policy.pricingVersion().equals(settings.pricingVersion());
        if (same) {
            return;
        }
        // Keep values and secrets out of logs; only the fact that the database policy won is observable.
        LOG.warn("LLM quota policy differs from environment; database policy retained (revision={}, globalResetEpoch={})",
                policy.configRevision(), policy.globalResetEpoch());
    }

    private static UsageRecord usageRecord(ReservationRow row) {
        return new UsageRecord(row.attemptId(), row.reservationId(), row.reservationStatus(),
                row.estimatedCost(), row.settledCost(), row.releasedCost(),
                BudgetMode.valueOf(row.budgetMode()), row.accountId(), row.pricingVersion());
    }

    private static QuotaPolicy mapPolicy(ResultSet rs, int rowNum) throws SQLException {
        return new QuotaPolicy(rs.getBigDecimal("seven_day_cost_limit"), rs.getBigDecimal("five_hour_cost_limit"),
                rs.getString("cost_unit"), rs.getString("pricing_version"), rs.getLong("config_revision"),
                rs.getLong("global_reset_epoch"), rs.getObject("updated_by", UUID.class),
                instant(rs, "updated_at"));
    }

    private static StateRow mapState(ResultSet rs, int rowNum) throws SQLException {
        return new StateRow(rs.getObject("account_id", UUID.class), rs.getLong("policy_revision"),
                rs.getLong("global_reset_epoch"), rs.getLong("account_reset_epoch"),
                rs.getObject("seven_day_window_id", UUID.class),
                rs.getObject("five_hour_window_id", UUID.class), instant(rs, "last_used_at"),
                rs.getLong("row_version"));
    }

    private static WindowRow mapWindow(ResultSet rs, int rowNum) throws SQLException {
        return new WindowRow(rs.getObject("window_id", UUID.class), rs.getObject("account_id", UUID.class),
                rs.getLong("policy_revision"), rs.getLong("global_reset_epoch"),
                rs.getLong("account_reset_epoch"), WindowType.valueOf(rs.getString("window_type")),
                instant(rs, "window_start"), instant(rs, "window_end"), rs.getBigDecimal("cost_limit"),
                rs.getBigDecimal("reserved_cost"), rs.getBigDecimal("settled_cost"));
    }

    private static ReservationRow mapReservation(ResultSet rs, int rowNum) throws SQLException {
        return new ReservationRow(rs.getObject("attempt_id", UUID.class),
                rs.getObject("reservation_id", UUID.class), rs.getObject("account_id", UUID.class),
                rs.getLong("policy_revision"), rs.getLong("global_reset_epoch"),
                rs.getLong("account_reset_epoch"), rs.getString("pricing_version"),
                rs.getObject("seven_day_window_id", UUID.class),
                rs.getObject("five_hour_window_id", UUID.class), rs.getString("budget_mode"),
                rs.getString("provider"), rs.getString("model_id"), rs.getString("operation"),
                rs.getString("stage"), rs.getBigDecimal("estimated_cost"), rs.getBigDecimal("reserved_cost"),
                rs.getBigDecimal("settled_cost"), rs.getBigDecimal("released_cost"),
                rs.getString("reservation_status"), instant(rs, "authorized_at"), instant(rs, "send_before"),
                rs.getString("provider_request_id"), rs.getString("usage_state"), instant(rs, "settled_at"),
                instant(rs, "released_at"), new ModelCosting.Rates(rs.getBigDecimal("input_credit_rate"),
                        rs.getBigDecimal("output_credit_rate"), rs.getBigDecimal("cache_hit_credit_rate")),
                QuotaProgress.read(rs));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static <T> T required(T value) {
        if (value == null) {
            throw new IllegalStateException("Quota transaction returned no result");
        }
        return value;
    }

    private record AccountRole(String role, String accountStatus) { }

    private record StateRow(UUID accountId, long policyRevision, long globalResetEpoch, long accountResetEpoch,
            UUID sevenDayWindowId, UUID fiveHourWindowId, Instant lastUsedAt, long rowVersion) { }

    private record WindowRow(UUID windowId, UUID accountId, long policyRevision, long globalResetEpoch,
            long accountResetEpoch, WindowType type, Instant start, Instant end, BigDecimal costLimit,
            BigDecimal reservedCost, BigDecimal settledCost) { }

    private record ReservationRow(UUID attemptId, UUID reservationId, UUID accountId, long policyRevision,
            long globalResetEpoch, long accountResetEpoch, String pricingVersion, UUID sevenDayWindowId,
            UUID fiveHourWindowId, String budgetMode, String provider, String modelId, String operation,
            String stage, BigDecimal estimatedCost, BigDecimal reservedCost, BigDecimal settledCost,
            BigDecimal releasedCost, String reservationStatus, Instant authorizedAt, Instant sendBefore,
            String providerRequestId, String usageState, Instant settledAt, Instant releasedAt,
            ModelCosting.Rates tokenCreditRates, QuotaProgress progress) { }
}
