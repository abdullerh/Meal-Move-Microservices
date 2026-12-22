package com.mealmove.vendor.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.*;

import java.io.Serializable;
import java.util.UUID;

@Embeddable
@Getter
@Setter
@EqualsAndHashCode
@NoArgsConstructor
@AllArgsConstructor
public class RestaurantStaffId implements Serializable {

    @Column(name = "restaurant_id")
    private UUID restaurantId;

    @Column(name = "user_id")
    private UUID userId;
}
