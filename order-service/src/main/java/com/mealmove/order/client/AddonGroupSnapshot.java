package com.mealmove.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Snapshot of an add-on group. {@code minSelect == maxSelect == 1} means "required single
 * choice"; {@code minSelect == 0} means the whole group is optional. Vendor-service has no
 * dedicated "required" column: required-ness is {@code minSelect >= 1}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AddonGroupSnapshot(UUID id, String name, int minSelect, int maxSelect,
                                 List<AddonSnapshot> addons) {

    public Optional<AddonSnapshot> findAddon(UUID addonId) {
        if (addonId == null || addons == null) return Optional.empty();
        return addons.stream().filter(a -> addonId.equals(a.id())).findFirst();
    }
}
