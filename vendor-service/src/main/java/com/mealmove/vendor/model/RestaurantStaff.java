package com.mealmove.vendor.model;

import com.mealmove.vendor.enums.StaffRole;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "restaurant_staff")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RestaurantStaff {

    @EmbeddedId
    private RestaurantStaffId id;

    @Enumerated(EnumType.STRING)
    @Column(name = "staff_role", nullable = false, length = 10)
    private StaffRole staffRole;

    /** NULL for the restaurant's first OWNER, who self-added it at creation. */
    @Column(name = "added_by")
    private UUID addedBy;

    @CreationTimestamp
    @Column(name = "added_at", nullable = false, updatable = false)
    private Instant addedAt;
}
