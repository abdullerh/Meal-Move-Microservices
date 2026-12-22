package com.mealmove.vendor.dto.response;

import com.mealmove.vendor.model.AddonGroup;

import java.util.List;
import java.util.UUID;

public record AddonGroupResponse(UUID id, String name, int minSelect, int maxSelect, List<AddonResponse> addons) {

    public static AddonGroupResponse from(AddonGroup g) {
        return new AddonGroupResponse(g.getId(), g.getName(), g.getMinSelect(), g.getMaxSelect(),
                g.getAddons().stream().map(AddonResponse::from).toList());
    }
}
