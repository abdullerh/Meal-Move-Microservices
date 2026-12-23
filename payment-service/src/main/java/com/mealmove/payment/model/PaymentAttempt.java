package com.mealmove.payment.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One row per Paystack transaction we start for an order. {@code (order_id, attempt_no)} is
 * unique; {@code reference} is unique and formatted {@code "MM-<orderId>-<attemptNo>"}. The
 * V1 migration also enforces at most one SUCCESS per order with a partial unique index.
 */
@Entity
@Table(name = "payment_attempts")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PaymentAttempt {
    @Id private UUID id;
    @Column(name = "order_id",      nullable = false, updatable = false) private UUID orderId;
    @Column(name = "customer_id",   nullable = false, updatable = false) private UUID customerId;
    @Column(name = "attempt_no",    nullable = false, updatable = false) private int attemptNo;
    @Column(nullable = false, unique = true, updatable = false)          private String reference;
    @Column(name = "amount_kobo",   nullable = false, updatable = false) private long amountKobo;
    @Column(nullable = false, length = 8)                                 private String currency;
    @Column(name = "access_code")                                         private String accessCode;
    @Column(name = "authorization_url")                                   private String authorizationUrl;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)                                private AttemptStatus status;
    @Column(name = "paystack_fee_kobo")                                   private Long paystackFeeKobo;
    @Column(name = "failure_code",    length = 64)                        private String failureCode;
    @Column(name = "failure_message", columnDefinition = "text")          private String failureMessage;
    @Column(name = "initialized_at",  nullable = false, updatable = false) private Instant initializedAt;
    @Column(name = "finalized_at")                                        private Instant finalizedAt;
    /** Copy of the order's payment-window close, snapshotted at initialize. NULL on V1 rows. */
    @Column(name = "order_payment_expires_at")                            private Instant orderPaymentExpiresAt;
    /** Last Paystack verify call for this attempt. Scheduler uses it to avoid hammering. */
    @Column(name = "last_verified_at")                                    private Instant lastVerifiedAt;
    /** True when Paystack took money we can't accept: double-charge, late-success race, or mismatch. Part 3 refunds. */
    @Column(name = "needs_refund", nullable = false)                      private boolean needsRefund;
    /** Paystack subaccount this payment splits to. Null on pre-Part-2 rows. */
    @Column(name = "subaccount_code",         updatable = false)          private String subaccountCode;
    /** Kobo Meal Move takes off the top for delivery fee, service fee, half the Paystack fee and vendor debts. Null on pre-Part-2 rows. */
    @Column(name = "transaction_charge_kobo", updatable = false)          private Long transactionChargeKobo;
    /** Paystack-fee estimate at initialize time. Null on pre-Part-2 rows. */
    @Column(name = "estimated_fee_kobo",      updatable = false)          private Long estimatedFeeKobo;
    /** Excess that couldn't fit into transaction_charge (desired - capped). Becomes future vendor debt in Part 3. */
    @Column(name = "carry_over_kobo",         nullable = false, updatable = false) private long carryOverKobo;
    @Version @Column(nullable = false) private long version;
}
