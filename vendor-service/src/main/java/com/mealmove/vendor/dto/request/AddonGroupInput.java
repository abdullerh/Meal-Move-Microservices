package com.mealmove.vendor.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.List;

public record AddonGroupInput(
        @NotBlank @Size(max = 100) String name,
        @PositiveOrZero int minSelect,
        @PositiveOrZero int maxSelect,
        @NotEmpty @Valid List<AddonInput> addons) {
}
