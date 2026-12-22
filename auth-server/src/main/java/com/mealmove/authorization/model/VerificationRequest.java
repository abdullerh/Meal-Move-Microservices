package com.mealmove.authorization.model;

import com.mealmove.authorization.enums.RequestStatus;
import com.mealmove.authorization.enums.VehicleType;
import com.mealmove.authorization.enums.VerificationLevel;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A user's application for the VENDOR or RIDER role. Decisions go through approve()/reject(),
 * which enforce the rules (only pending requests; admins cannot review themselves).
 */
@Entity
@Table(name = "verification_requests")
@Getter
@Setter
@NoArgsConstructor
public class VerificationRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private User user;

    /** The role being applied for: VENDOR or RIDER. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "role_name", nullable = false, updatable = false)
    private Role role;

    /** BASIC or STANDARD. The admin may approve at a different level than requested. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private VerificationLevel level = VerificationLevel.BASIC;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private RequestStatus status = RequestStatus.PENDING;

    @Column(name = "reviewed_by")
    private UUID reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "reviewer_notes", length = 1000)
    private String reviewerNotes;

    @OneToMany(mappedBy = "request", cascade = CascadeType.ALL, orphanRemoval = true)
    @Setter(AccessLevel.NONE)
    private List<VerificationDocument> documents = new ArrayList<>();

    @Version
    private Long version;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Only set when role == RIDER. Determines which documents are required. */
    @Enumerated(EnumType.STRING)
    @Column(name = "vehicle_type", length = 15)
    private VehicleType vehicleType;


    public VerificationRequest(User user, Role role, VerificationLevel level, VehicleType vehicleType) {
        this.user = user;
        this.role = role;
        this.level = level;
        this.vehicleType = vehicleType;
    }

    public VerificationRequest(User user, Role role, VerificationLevel level) {
        this.user = user;
        this.role = role;
        this.level = level;
    }

    public void addDocument(VerificationDocument document) {
        document.setRequest(this);
        documents.add(document);
    }

    public void approve(UUID adminId, VerificationLevel grantedLevel, String notes, Instant now) {
        requireReviewable(adminId);
        status = RequestStatus.APPROVED;
        level = grantedLevel;
        reviewedBy = adminId;
        reviewedAt = now;
        reviewerNotes = notes;
    }

    public void reject(UUID adminId, String reason, Instant now) {
        requireReviewable(adminId);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A rejection reason is required");
        }
        status = RequestStatus.REJECTED;
        reviewedBy = adminId;
        reviewedAt = now;
        rejectionReason = reason;
    }

    private void requireReviewable(UUID adminId) {
        if (status != RequestStatus.PENDING) {
            throw new IllegalStateException("This application has already been decided");
        }
        if (adminId.equals(user.getId())) {
            throw new IllegalStateException("Admins cannot review their own application");
        }
    }
}
