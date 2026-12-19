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

    void authorize(ModelBudgetPort.Authorization authorization, Instant sendBefore, Instant authorizedAt) {
        this.accountId = authorization.accountId();
        this.budgetMode = authorization.budgetMode().name();
        this.pricingVersion = authorization.pricingVersion();
        this.estimatedCost = authorization.estimatedCost();
        this.budgetReservationId = authorization.reservationId();
        this.authorizedAt = authorizedAt;
        this.sendBefore = sendBefore;
    }

    ModelCall toCall() {
        return new ModelCall(callId, provider, model, operation, purpose, startedAt, outcome, latencyMs,
                inputCount, dimensions, tokensIn, tokensOut, totalTokens, providerRequestId, errorCode,
                retryOfCallId, requestKey);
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
        return entity;
    }
}
