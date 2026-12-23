package com.mealmove.payment.dto;

import java.util.UUID;

public record InitializePaymentResponse(UUID paymentAttemptId, String reference,
                                        String authorizationUrl, String accessCode,
                                        long amountKobo) {}
