package com.mealmove.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Timings for the payment flow. Defaults live in {@code application.yml}; the comments
 * there explain the trade-offs.
 *
 * @param windowClosingGrace   initialize refuses when fewer than this remains of the
 *                             order's 20-min payment window.
 * @param pendingReuseWindow   a PENDING attempt younger than this is reused on a
 *                             repeated initialize instead of allocating a new row.
 * @param earlyReverifyAfter   Phase A: an attempt older than this gets re-verified
 *                             with Paystack (webhook fallback).
 * @param finalReverifyGrace   Phase B: one final verify runs this long after the order's
 *                             payment window closed.
 * @param lateRecoveryWindow   Phase B stops sweeping an attempt older than this - long
 *                             enough to catch very delayed webhooks, short enough to
 *                             keep the sweep bounded.
 * @param verifyMinInterval    minimum gap between successive verify calls for the same
 *                             attempt - prevents the sweep from hammering Paystack.
 * @param reverifySweepInterval the scheduler's fixed delay (ms).
 */
@ConfigurationProperties(prefix = "mealmove.payment")
public record PaymentProperties(Duration windowClosingGrace,
                                Duration pendingReuseWindow,
                                Duration earlyReverifyAfter,
                                Duration finalReverifyGrace,
                                Duration lateRecoveryWindow,
                                Duration verifyMinInterval,
                                long reverifySweepInterval) {}
