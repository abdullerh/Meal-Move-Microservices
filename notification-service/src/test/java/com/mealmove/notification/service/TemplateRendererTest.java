package com.mealmove.notification.service;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateRendererTest {

    private final TemplateRenderer renderer = new TemplateRenderer();

    @Test
    void substitutesPlaceholdersInBody() {
        String body = renderer.renderBody("OTP_CODE", Map.of("code", "483920"));
        assertThat(body).contains("Your Meal Move verification code is: 483920");
        assertThat(body).doesNotContain("{code}");
    }

    @Test
    void subjectIsRenderedTrimmed() {
        assertThat(renderer.renderSubject("OTP_CODE", Map.of())).isEqualTo("Your Meal Move code");
    }

    @Test
    void codeCarryingSetKnowsTheTemplates() {
        assertThat(renderer.isCodeCarrying("OTP_CODE")).isTrue();
        assertThat(renderer.isCodeCarrying("PAYOUT_CHANGE_REQUESTED")).isTrue();
        assertThat(renderer.isCodeCarrying("PAYOUT_ACCOUNT_ADDED")).isFalse();
    }

    @Test
    void unknownTemplateThrowsClearly() {
        try {
            renderer.renderBody("NOT_A_TEMPLATE", Map.of());
        } catch (IllegalArgumentException ex) {
            assertThat(ex.getMessage()).contains("NOT_A_TEMPLATE");
            return;
        }
        throw new AssertionError("expected IllegalArgumentException");
    }
}
