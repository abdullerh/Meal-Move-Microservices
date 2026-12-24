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
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    public static final Set<String> CODE_CARRYING_TEMPLATES = Set.of("OTP_CODE", "PAYOUT_CONFIRM_CODE");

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
                // Blank values are treated as "not supplied" - skip, so the unfilled-placeholder
                // scan fires on them. Non-blank values are substituted even if they're just
                // a single character; the caller owns what counts as meaningful.
                String v = e.getValue();
                if (v == null || v.isBlank()) continue;
                result = result.replace("{" + e.getKey() + "}", v);
            }
        }
        return result;
    }

    /** Matches an unexpanded {placeholder}: a leading letter or underscore, then word chars. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)}");

    /**
     * Returns the sorted set of placeholder KEYS still present in any of the rendered pieces.
     * The output never contains values from the source - only the key names - so it is safe
     * to log. An empty set means every placeholder was filled.
     */
    public static Set<String> findUnfilledPlaceholders(String... rendered) {
        Set<String> keys = new TreeSet<>();
        for (String r : rendered) {
            if (r == null) continue;
            Matcher m = PLACEHOLDER.matcher(r);
            while (m.find()) keys.add(m.group(1));
        }
        return keys;
    }
}
