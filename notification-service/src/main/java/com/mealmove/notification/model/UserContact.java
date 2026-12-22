package com.mealmove.notification.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_contacts")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class UserContact {
    @Id @Column(name = "user_id", nullable = false, updatable = false) private UUID userId;
    @Column(name = "full_name") private String fullName;
    private String email;
    private String phone;
    @UpdateTimestamp @Column(name = "updated_at", nullable = false) private Instant updatedAt;
}
