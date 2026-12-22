package com.mealmove.authorization.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

/** Proof that a user accepted an exact agreement text. Never updated or deleted. */
@Entity
@Table(name = "agreement_acceptances")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AgreementAcceptance {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "version_hash", nullable = false, updatable = false)
    private AgreementVersion agreementVersion;

    @Column(name = "ip_address", nullable = false, updatable = false, length = 45)
    private String ipAddress;

    @Column(name = "device_info", nullable = false, updatable = false, length = 300)
    private String deviceInfo;

    @CreationTimestamp
    @Column(name = "accepted_at", nullable = false, updatable = false)
    private Instant acceptedAt;
}
