package com.mealmove.order.controller;

import com.mealmove.order.dto.request.CreateFeeBandRequest;
import com.mealmove.order.dto.request.UpdateFeeBandRequest;
import com.mealmove.order.dto.request.UpdatePricingSettingsRequest;
import com.mealmove.order.dto.response.FeeBandResponse;
import com.mealmove.order.dto.response.PricingSettingsResponse;
import com.mealmove.order.service.PricingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Admin API. Also gated at the gateway (all {@code /api/v1/admin/pricing/**} is routed there
 *  with hasAnyRole('ADMIN','SUPERADMIN')). */
@RestController
@RequestMapping("/api/v1/admin/pricing")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
public class AdminPricingController {

    private final PricingService pricingService;

    @GetMapping("/bands")
    public List<FeeBandResponse> listBands() {
        return pricingService.listBands();
    }

    @PostMapping("/bands")
    public ResponseEntity<FeeBandResponse> createBand(@RequestBody @Valid CreateFeeBandRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(pricingService.createBand(request));
    }

    @PatchMapping("/bands/{id}")
    public FeeBandResponse updateBand(@PathVariable short id, @RequestBody @Valid UpdateFeeBandRequest request) {
        return pricingService.updateBand(id, request);
    }

    @DeleteMapping("/bands/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteBand(@PathVariable short id) {
        pricingService.deleteBand(id);
    }

    @GetMapping("/settings")
    public PricingSettingsResponse getSettings() {
        return pricingService.getSettings();
    }

    @PatchMapping("/settings")
    public PricingSettingsResponse updateSettings(@RequestBody @Valid UpdatePricingSettingsRequest request) {
        return pricingService.updateSettings(request);
    }
}
