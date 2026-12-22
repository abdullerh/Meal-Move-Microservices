package com.mealmove.notification.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

/**
 * Loads subject/body text files from {@code classpath:notification-templates/} and
 * substitutes {@code {placeholder}} tokens. No templating library - a map and a loop are
 * enough for plain-text subject and body.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TemplateRenderer {

    /** Hard-coded set: templates whose body MUST never be stored as an in-app notification. */
    public static final Set<String> CODE_CARRYING_TEMPLATES = Set.of("OTP_CODE", "PAYOUT_CHANGE_REQUESTED");

    /**
     * The redacted body + subject that replaces the original once the delivery is terminal.
     * Keep it generic enough that a leaked backup file never exposes which code it carried.
     */
    public static final String REDACTED_BODY = "Your Meal Move code is ******";
    public static final String REDACTED_SUBJECT = "Your Meal Move code";

    @PostConstruct
    void ensureTemplatesExist() {
        for (String key : CODE_CARRYING_TEMPLATES) {
            if (!new ClassPathResource("notification-templates/" + key + ".body.txt").exists()) {
                throw new IllegalStateException("Missing template file for code-carrying key: " + key);
            }
        }
    }

    public boolean isCodeCarrying(String template) {
        return CODE_CARRYING_TEMPLATES.contains(template);
    }

    public String renderSubject(String template, Map<String, String> params) {
        return substitute(read("notification-templates/" + template + ".subject.txt"), params).trim();
    }

    public String renderBody(String template, Map<String, String> params) {
        return substitute(read("notification-templates/" + template + ".body.txt"), params);
    }

    private String read(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Unknown template: " + path, ex);
        }
    }

    private String substitute(String raw, Map<String, String> params) {
        String result = raw;
        if (params != null) {
            for (Map.Entry<String, String> e : params.entrySet()) {
                result = result.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
            }
        }
        return result;
    }
}
