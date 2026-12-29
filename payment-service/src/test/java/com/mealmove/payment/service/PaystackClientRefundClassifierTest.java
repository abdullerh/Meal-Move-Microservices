package com.mealmove.payment.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tiny unit test for {@link PaystackClient#isAlreadyRefunded(PaystackClient.PaystackError)}.
 * The classifier drives the "no double refunds" path; getting it wrong either re-posts a
 * refund or black-holes a legitimate 4xx, so it's worth pinning down separately.
 */
class PaystackClientRefundClassifierTest {

    @Test
    void code_refund_exists_is_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(
                new PaystackClient.PaystackError("false", "x", "y", "refund_exists")))
                .isTrue();
    }

    @Test
    void code_transaction_not_refundable_is_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(
                new PaystackClient.PaystackError("false", "x", "y", "transaction_not_refundable")))
                .isTrue();
    }

    @Test
    void message_mentioning_already_and_refund_is_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(new PaystackClient.PaystackError(
                "false", "This transaction has already been refunded", "validation_error", null)))
                .isTrue();
    }

    @Test
    void message_fully_refunded_is_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(new PaystackClient.PaystackError(
                "false", "The transaction has been fully refunded", "validation_error", null)))
                .isTrue();
    }

    @Test
    void message_cannot_be_refunded_is_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(new PaystackClient.PaystackError(
                "false", "Transaction cannot be refunded", "validation_error", null)))
                .isTrue();
    }

    @Test
    void unrelated_4xx_is_not_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(new PaystackClient.PaystackError(
                "false", "Invalid amount", "validation_error", "invalid_amount")))
                .isFalse();
    }

    @Test
    void empty_error_is_not_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(PaystackClient.PaystackError.empty()))
                .isFalse();
    }

    @Test
    void null_error_is_not_already_refunded() {
        assertThat(PaystackClient.isAlreadyRefunded(null)).isFalse();
    }
}
