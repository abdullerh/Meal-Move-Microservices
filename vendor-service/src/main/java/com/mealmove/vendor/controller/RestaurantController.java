package com.mealmove.vendor.controller;

import com.mealmove.vendor.dto.request.AddStaffRequest;
import com.mealmove.vendor.dto.request.CreateRestaurantRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantLocationRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantPackagingFeeRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantRequest;
import com.mealmove.vendor.dto.response.RestaurantResponse;
import com.mealmove.vendor.dto.response.StaffResponse;
import com.mealmove.vendor.service.RestaurantService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/restaurants")
@RequiredArgsConstructor
public class RestaurantController {

    private final RestaurantService restaurantService;

    @PostMapping
    @PreAuthorize("hasAnyRole('VENDOR', 'SUPERADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public RestaurantResponse create(@AuthenticationPrincipal Jwt jwt,
                                     @Valid @RequestBody CreateRestaurantRequest request) {
        return restaurantService.create(UUID.fromString(jwt.getSubject()), request);
    }

    @GetMapping("/{restaurantId}")
    public RestaurantResponse get(@PathVariable UUID restaurantId) {
        return restaurantService.get(restaurantId);
    }

    @PutMapping("/{restaurantId}")
    @PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")
    public RestaurantResponse update(@PathVariable UUID restaurantId,
                                     @Valid @RequestBody UpdateRestaurantRequest request) {
        return restaurantService.update(restaurantId, request);
    }

    @PatchMapping("/{restaurantId}/location")
    @PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")
    public RestaurantResponse setLocation(@PathVariable UUID restaurantId,
                                          @Valid @RequestBody UpdateRestaurantLocationRequest request) {
        return restaurantService.setLocation(restaurantId, request);
    }

    @PatchMapping("/{restaurantId}/packaging-fee")
    @PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")
    public RestaurantResponse setPackagingFee(@PathVariable UUID restaurantId,
                                              @Valid @RequestBody UpdateRestaurantPackagingFeeRequest request) {
        return restaurantService.setPackagingFee(restaurantId, request);
    }

    @PatchMapping("/{restaurantId}/open")
    @PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")
    public RestaurantResponse setOpen(@PathVariable UUID restaurantId, @RequestParam boolean open) {
        return restaurantService.setOpen(restaurantId, open);
    }

    @PatchMapping("/{restaurantId}/pause")
    @PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")
    public RestaurantResponse pause(@PathVariable UUID restaurantId, @RequestParam int minutes) {
        return restaurantService.pause(restaurantId, minutes);
    }

    @PatchMapping("/{restaurantId}/resume")
    @PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")
    public RestaurantResponse resume(@PathVariable UUID restaurantId) {
        return restaurantService.resume(restaurantId);
    }

    @GetMapping("/{restaurantId}/staff")
    @PreAuthorize("@restaurantAccess.isStaff(#restaurantId, authentication)")
    public List<StaffResponse> listStaff(@PathVariable UUID restaurantId) {
        return restaurantService.listStaff(restaurantId);
    }

    @PostMapping("/{restaurantId}/staff")
    @PreAuthorize("@restaurantAccess.isOwner(#restaurantId, authentication)")
    @ResponseStatus(HttpStatus.CREATED)
    public StaffResponse addStaff(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID restaurantId,
                                  @Valid @RequestBody AddStaffRequest request) {
        return restaurantService.addStaff(restaurantId, UUID.fromString(jwt.getSubject()), request);
    }

    @DeleteMapping("/{restaurantId}/staff/{userId}")
    @PreAuthorize("@restaurantAccess.isOwner(#restaurantId, authentication)")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeStaff(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID restaurantId,
                            @PathVariable UUID userId) {
        restaurantService.removeStaff(restaurantId, UUID.fromString(jwt.getSubject()), userId);
    }

    @GetMapping("/{restaurantId}/staff/me")
    public ResponseEntity<Void> amIStaff(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID restaurantId) {
        return restaurantService.isStaff(restaurantId, UUID.fromString(jwt.getSubject()))
                ? ResponseEntity.ok().build()
                : ResponseEntity.notFound().build();
    }

    /**
     * Payment-service's ownership check. Returns {@code {"role":"OWNER|MANAGER|STAFF"}} or 404.
     * Separate from {@code /staff/me} because payout-account changes are OWNER-only and the
     * caller must see which specific role they hold - not just whether they're on staff.
     */
    @GetMapping("/{restaurantId}/staff/me/role")
    public ResponseEntity<StaffRoleResponse> myStaffRole(@AuthenticationPrincipal Jwt jwt,
                                                        @PathVariable UUID restaurantId) {
        return restaurantService.staffRoleOf(restaurantId, UUID.fromString(jwt.getSubject()))
                .<ResponseEntity<StaffRoleResponse>>map(role -> ResponseEntity.ok(new StaffRoleResponse(role.name())))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record StaffRoleResponse(String role) {}
}
