package com.mealmove.vendor.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateRestaurantRequest(
        @NotBlank
        @NotNull
        @Size(max = 150) String name,

        @Size(max = 1000) String description,

        @NotBlank
        @NotNull
        @Size(max = 300) String address,

        @NotBlank
        @NotNull
        @Size(max = 20) String phone) {
}
