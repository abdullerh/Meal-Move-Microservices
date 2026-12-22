package com.mealmove.vendor.model;

import com.mealmove.vendor.enums.TrustLevel;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

/** Mirrors Auth's verification outcome for display only (the trust badge) - never gates access. */
@Entity
@Table(name = "vendor_profiles")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class VendorProfile {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "trust_level", nullable = false, length = 10)
    private TrustLevel trustLevel;

    @Column(name = "granted_at", nullable = false)
    private Instant grantedAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
