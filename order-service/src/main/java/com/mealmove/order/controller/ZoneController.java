package com.mealmove.order.controller;

import com.mealmove.order.dto.request.NearestZoneRequest;
import com.mealmove.order.dto.response.NearestZoneResponse;
import com.mealmove.order.dto.response.ZoneResponse;
import com.mealmove.order.enums.ZoneCategory;
import com.mealmove.order.service.ZoneService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;

/** Public read API. See {@link com.mealmove.order.service.ZoneService} for semantics. */
@RestController
@RequestMapping("/api/v1/zones")
@RequiredArgsConstructor
public class ZoneController {

    private final ZoneService zoneService;

    @GetMapping
    public List<ZoneResponse> list(@RequestParam(required = false) ZoneCategory category) {
        return zoneService.listActive(Optional.ofNullable(category));
    }

    @PostMapping("/nearest")
    public ResponseEntity<NearestZoneResponse> nearest(@RequestBody @Valid NearestZoneRequest request) {
        return ResponseEntity.ok(zoneService.findNearest(request.latitude(), request.longitude()));
    }
}
