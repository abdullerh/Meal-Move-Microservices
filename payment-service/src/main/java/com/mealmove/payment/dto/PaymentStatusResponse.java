package com.mealmove.payment.dto;

import com.mealmove.payment.model.AttemptStatus;

import java.time.Instant;
import java.util.UUID;

public record PaymentStatusResponse(UUID paymentAttemptId, String reference, AttemptStatus status,
                                    long amountKobo, Long paystackFeeKobo,
                                    Instant finalizedAt, String failureCode) {}
