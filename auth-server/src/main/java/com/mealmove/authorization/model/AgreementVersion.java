package com.mealmove.authorization.model;

import com.mealmove.authorization.enums.AgreementType;
import com.mealmove.authorization.util.HashUtils;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

/**
 * One exact text of an agreement. The SHA-256 hash of the text is the primary key, so the same
 * text always has the same key and editing a single word produces a new row.
 */
@Entity
@Table(name = "agreement_versions")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AgreementVersion {

    @Id
    @Column(name = "hash", nullable = false, updatable = false, length = 64)
    private String hash;

    @Enumerated(EnumType.STRING)
    @Column(name = "agreement_type", nullable = false, updatable = false, length = 30)
    private AgreementType agreementType;

    @Column(name = "version_label", nullable = false, updatable = false, length = 20)
    private String versionLabel;

    @Column(name = "content", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String content;

    /** The newest version with effective_from <= now is the one users must accept. */
    @Column(name = "effective_from", nullable = false, updatable = false)
    private Instant effectiveFrom;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Always create versions through this factory so the hash always matches the content. */
    public static AgreementVersion create(AgreementType type, String versionLabel,
                                          String content, Instant effectiveFrom) {
        return AgreementVersion.builder()
                .hash(HashUtils.sha256Hex(content))
                .agreementType(type)
                .versionLabel(versionLabel)
                .content(content)
                .effectiveFrom(effectiveFrom)
                .build();
    }

}
