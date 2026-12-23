package com.mealmove.vendor.service.impl;

import com.mealmove.vendor.dto.request.AddStaffRequest;
import com.mealmove.vendor.dto.request.CreateRestaurantRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantLocationRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantPackagingFeeRequest;
import com.mealmove.vendor.dto.request.UpdateRestaurantRequest;
import com.mealmove.vendor.dto.response.RestaurantResponse;
import com.mealmove.vendor.dto.response.StaffResponse;
import com.mealmove.vendor.enums.StaffRole;
import com.mealmove.vendor.event.RestaurantStaffAddedEvent;
import com.mealmove.vendor.event.VendorEventPublisher;
import com.mealmove.vendor.exception.ApiException;
import com.mealmove.vendor.model.Restaurant;
import com.mealmove.vendor.model.RestaurantStaff;
import com.mealmove.vendor.model.RestaurantStaffId;
import com.mealmove.vendor.model.VendorProfile;
import com.mealmove.vendor.repository.RestaurantRepository;
import com.mealmove.vendor.repository.RestaurantStaffRepository;
import com.mealmove.vendor.repository.VendorProfileRepository;
import com.mealmove.vendor.service.RestaurantService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RestaurantServiceImpl implements RestaurantService {

    private final RestaurantRepository restaurantRepository;
    private final RestaurantStaffRepository staffRepository;
    private final VendorProfileRepository vendorProfileRepository;
    private final VendorEventPublisher eventPublisher;

    @Override
    @Transactional
    public RestaurantResponse create(UUID ownerId, CreateRestaurantRequest request) {
        Restaurant restaurant = restaurantRepository.save(Restaurant.builder()
                .name(request.name())
                .description(request.description())
                .address(request.address())
                .phone(request.phone())
                .createdBy(ownerId)
                .build());

        // The creator becomes OWNER automatically - addedBy is null, same convention as Auth's
        // self-registration (no one "granted" it, the system did).
        staffRepository.save(RestaurantStaff.builder()
                .id(new RestaurantStaffId(restaurant.getId(), ownerId))
                .staffRole(StaffRole.OWNER)
                .addedBy(null)
                .build());

        return toResponse(restaurant);
    }

    @Override
    @Transactional(readOnly = true)
    public RestaurantResponse get(UUID restaurantId) {
        return toResponse(loadRestaurant(restaurantId));
    }

    @Override
    @Transactional
    public RestaurantResponse update(UUID restaurantId, UpdateRestaurantRequest request) {
        Restaurant restaurant = loadRestaurant(restaurantId);
        restaurant.setName(request.name());
        restaurant.setDescription(request.description());
        restaurant.setAddress(request.address());
        restaurant.setPhone(request.phone());
        return toResponse(restaurant);
    }

    @Override
    @Transactional
    public RestaurantResponse setLocation(UUID restaurantId, UpdateRestaurantLocationRequest request) {
        Restaurant restaurant = loadRestaurant(restaurantId);
        restaurant.setLatitude(request.latitude());
        restaurant.setLongitude(request.longitude());
        return toResponse(restaurant);
    }

    @Override
    @Transactional
    public RestaurantResponse setPackagingFee(UUID restaurantId, UpdateRestaurantPackagingFeeRequest request) {
        Restaurant restaurant = loadRestaurant(restaurantId);
        restaurant.setPackagingFee(request.packagingFee());
        return toResponse(restaurant);
    }

    @Override
    @Transactional
    public RestaurantResponse setOpen(UUID restaurantId, boolean open) {
        Restaurant restaurant = loadRestaurant(restaurantId);
        restaurant.setOpen(open);
        return toResponse(restaurant);
    }

    @Override
    @Transactional
    public RestaurantResponse pause(UUID restaurantId, int minutes) {
        if (minutes != 15 && minutes != 30 && minutes != 60) {
            throw ApiException.badRequest("INVALID_PAUSE_DURATION", "Pause duration must be 15, 30, or 60 minutes");
        }
        Restaurant restaurant = loadRestaurant(restaurantId);
        restaurant.setPausedUntil(Instant.now().plus(Duration.ofMinutes(minutes)));
        return toResponse(restaurant);
    }

    @Override
    @Transactional
    public RestaurantResponse resume(UUID restaurantId) {
        Restaurant restaurant = loadRestaurant(restaurantId);
        restaurant.setPausedUntil(null);
        return toResponse(restaurant);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffResponse> listStaff(UUID restaurantId) {
        return staffRepository.findById_RestaurantId(restaurantId).stream()
                .map(StaffResponse::from)
                .toList();
    }

    @Override
    @Transactional
    public StaffResponse addStaff(UUID restaurantId, UUID actorId, AddStaffRequest request) {
        if (request.staffRole() == StaffRole.OWNER) {
            throw ApiException.badRequest("CANNOT_ADD_OWNER", "Ownership can't be granted this way");
        }
        if (staffRepository.existsById_RestaurantIdAndId_UserId(restaurantId, request.userId())) {
            throw ApiException.conflict("ALREADY_STAFF", "This person is already staff at this restaurant");
        }

        RestaurantStaff staff = staffRepository.save(RestaurantStaff.builder()
                .id(new RestaurantStaffId(restaurantId, request.userId()))
                .staffRole(request.staffRole())
                .addedBy(actorId)
                .build());

        // Auth grants VENDOR off this event, skipping review (an owner vouching is enough - see
        // the "staff don't need review" decision). Not yet live - see build summary.
        eventPublisher.publish(new RestaurantStaffAddedEvent(
                restaurantId, request.userId(), request.staffRole(), actorId, Instant.now()));

        return StaffResponse.from(staff);
    }

    @Override
    @Transactional
    public void removeStaff(UUID restaurantId, UUID actorId, UUID targetUserId) {
        RestaurantStaff target = staffRepository.findById_RestaurantIdAndId_UserId(restaurantId, targetUserId)
                .orElseThrow(() -> ApiException.notFound("STAFF_NOT_FOUND", "This person is not staff here"));

        if (target.getStaffRole() == StaffRole.OWNER) {
            long ownerCount = staffRepository.countById_RestaurantIdAndStaffRole(restaurantId, StaffRole.OWNER);
            if (ownerCount <= 1) {
                throw ApiException.conflict("LAST_OWNER", "A restaurant must keep at least one owner");
            }
        }

        staffRepository.delete(target);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isStaff(UUID restaurantId, UUID userId) {
        return staffRepository.existsById_RestaurantIdAndId_UserId(restaurantId, userId);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<com.mealmove.vendor.enums.StaffRole> staffRoleOf(UUID restaurantId, UUID userId) {
        return staffRepository.findById_RestaurantIdAndId_UserId(restaurantId, userId)
                .map(com.mealmove.vendor.model.RestaurantStaff::getStaffRole);
    }

    private Restaurant loadRestaurant(UUID restaurantId) {
        return restaurantRepository.findById(restaurantId)
                .orElseThrow(() -> ApiException.notFound("RESTAURANT_NOT_FOUND", "Restaurant not found"));
    }

    private RestaurantResponse toResponse(Restaurant restaurant) {
        var trustLevel = vendorProfileRepository.findById(restaurant.getCreatedBy())
                .map(VendorProfile::getTrustLevel)
                .orElse(null);
        return RestaurantResponse.from(restaurant, trustLevel);
    }
}
