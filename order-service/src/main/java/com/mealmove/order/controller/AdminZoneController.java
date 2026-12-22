package com.mealmove.order.controller;

import com.mealmove.order.dto.request.CreateZoneRequest;
import com.mealmove.order.dto.request.UpdateZoneRequest;
import com.mealmove.order.dto.response.ZoneResponse;
import com.mealmove.order.service.ZoneService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Admin API. {@code hasAnyRole('ADMIN','SUPERADMIN')} is also enforced at the gateway
 *  for defence in depth, since all {@code /api/v1/admin/**} paths are gated there. */
@RestController
@RequestMapping("/api/v1/admin/zones")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
public class AdminZoneController {

    private final ZoneService zoneService;

    @PostMapping
    public ResponseEntity<ZoneResponse> create(@RequestBody @Valid CreateZoneRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(zoneService.create(request));
    }

    @PatchMapping("/{code}")
    public ZoneResponse update(@PathVariable short code, @RequestBody @Valid UpdateZoneRequest request) {
        return zoneService.update(code, request);
    }

    @PatchMapping("/{code}/deactivate")
    public ZoneResponse deactivate(@PathVariable short code) {
        return zoneService.setActive(code, false);
    }

    @PatchMapping("/{code}/activate")
    public ZoneResponse activate(@PathVariable short code) {
        return zoneService.setActive(code, true);
    }
}
