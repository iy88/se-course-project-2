package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "model_attempt")
public class ModelCallEntity {
    @Id
    @Column(name = "call_id", nullable = false)
    private UUID callId;

    @Column(nullable = false)
    private String provider;

    @Column(nullable = false)
    private String model;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ModelUsagePort.Operation operation;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ModelUsagePort.Purpose purpose;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ModelUsagePort.Outcome outcome;

    @Column(name = "latency_ms")
    private Long latencyMs;

    @Column(name = "input_count")
    private Integer inputCount;

    private Integer dimensions;

    @Column(name = "tokens_in")
    private Long tokensIn;

    @Column(name = "tokens_out")
    private Long tokensOut;

    @Column(name = "total_tokens")
    private Long totalTokens;

    @Column(name = "provider_request_id")
    private String providerRequestId;

    @Column(name = "error_code")
    private String errorCode;

    @Column(name = "retry_of_call_id")
    private UUID retryOfCallId;

    @Column(name = "request_key")
    private String requestKey;

    @Column(name = "answer_version_id")
    private UUID answerVersionId;

    @Column(name = "account_id")
    private UUID accountId;

    @Column(name = "budget_mode")
    private String budgetMode;

    @Column(name = "pricing_version")
    private String pricingVersion;

    @Column(name = "estimated_cost")
    private BigDecimal estimatedCost;

    @Column(name = "actual_cost")
    private BigDecimal actualCost;

    @Column(name = "budget_reservation_id")
    private UUID budgetReservationId;

    @Column(name = "authorized_at")
    private Instant authorizedAt;

    @Column(name = "send_before")
    private Instant sendBefore;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "cache_hit_input_tokens")
    private Long cacheHitInputTokens;

    @Column(name = "outbound_state", nullable = false)
    private String outboundState;

    @Column(name = "provider_permit_ref")
    private String providerPermitRef;

    @Column(name = "provider_permit_expires_at")
    private Instant providerPermitExpiresAt;

    @Column(name = "input_credit_rate")
    private BigDecimal inputCreditRate;

    @Column(name = "output_credit_rate")
    private BigDecimal outputCreditRate;

    @Column(name = "cache_hit_credit_rate")
    private BigDecimal cacheHitCreditRate;

    protected ModelCallEntity() {
    }

    public UUID callId() {
        return callId;
    }

    public String provider() {
        return provider;
    }

    public String model() {
        return model;
    }

    public ModelUsagePort.Operation operation() {
        return operation;
    }

    public ModelUsagePort.Purpose purpose() {
        return purpose;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public ModelUsagePort.Outcome outcome() {
        return outcome;
    }

    public Long latencyMs() {
        return latencyMs;
    }

    public Integer inputCount() {
        return inputCount;
    }

    public Integer dimensions() {
        return dimensions;
    }

    public Long tokensIn() {
        return tokensIn;
    }

    public Long tokensOut() {
        return tokensOut;
    }

    public Long totalTokens() {
        return totalTokens;
    }

    public String providerRequestId() {
        return providerRequestId;
    }

    public String errorCode() {
        return errorCode;
    }

    public UUID retryOfCallId() {
        return retryOfCallId;
    }

    public UUID answerVersionId() {
        return answerVersionId;
    }

    public String requestKey() {
        return requestKey;
    }

    public Long cacheHitInputTokens() {
        return cacheHitInputTokens;
    }

    public Instant sentAt() {
        return sentAt;
    }

    public Instant endedAt() {
        return endedAt;
    }

    void authorize(ModelBudgetPort.Authorization authorization, Instant sendBefore, Instant authorizedAt) {
        authorize(authorization, sendBefore, authorizedAt, null, null);
    }

    void authorize(ModelBudgetPort.Authorization authorization, Instant sendBefore, Instant authorizedAt,
            String providerPermitRef, Instant providerPermitExpiresAt) {
        this.accountId = authorization.accountId();
        this.budgetMode = authorization.budgetMode().name();
        this.pricingVersion = authorization.pricingVersion();
        this.estimatedCost = authorization.estimatedCost();
        this.budgetReservationId = authorization.reservationId();
        this.authorizedAt = authorizedAt;
        this.sendBefore = sendBefore;
        this.outboundState = "AUTHORIZED";
        this.providerPermitRef = providerPermitRef;
        this.providerPermitExpiresAt = providerPermitExpiresAt;
        if (authorization.tokenCreditRates() != null) {
            this.inputCreditRate = authorization.tokenCreditRates().input();
            this.outputCreditRate = authorization.tokenCreditRates().output();
            this.cacheHitCreditRate = authorization.tokenCreditRates().cacheHit();
        }
    }

    ModelCall toCall() {
        boolean sent = sentAt != null || (outcome != ModelUsagePort.Outcome.PREPARED
                && !"EMBEDDING_RECOVERY_UNKNOWN".equals(errorCode)
                && !"MODEL_RECOVERY_UNCONFIRMED".equals(errorCode)
                && !"AUTHORIZED".equals(outboundState));
        Instant effectiveSentAt = sent ? (sentAt != null ? sentAt : startedAt) : null;
        return new ModelCall(callId, provider, model, operation, purpose, startedAt, outcome, latencyMs,
                inputCount, dimensions, tokensIn, tokensOut, totalTokens, providerRequestId, errorCode,
                retryOfCallId, requestKey, answerVersionId, cacheHitInputTokens, effectiveSentAt, endedAt);
    }

    static ModelCallEntity prepared(ModelCall call) {
        var entity = new ModelCallEntity();
        entity.callId = call.callId();
        entity.provider = call.provider();
        entity.model = call.model();
        entity.operation = call.operation();
        entity.purpose = call.purpose();
        entity.startedAt = call.startedAt();
        entity.outcome = call.outcome();
        entity.latencyMs = call.latencyMs();
        entity.inputCount = call.inputCount();
        entity.dimensions = call.dimensions();
        entity.tokensIn = call.tokensIn();
        entity.tokensOut = call.tokensOut();
        entity.totalTokens = call.totalTokens();
        entity.providerRequestId = call.providerRequestId();
        entity.errorCode = call.errorCode();
        entity.retryOfCallId = call.retryOfCallId();
        entity.requestKey = call.requestKey();
        entity.answerVersionId = call.answerVersionId();
        entity.cacheHitInputTokens = call.cacheHitInputTokens();
        entity.sentAt = call.sentAt();
        entity.endedAt = call.endedAt();
        entity.outboundState = "PREPARED";
        return entity;
    }
}
