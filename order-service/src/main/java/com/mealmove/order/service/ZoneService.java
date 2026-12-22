package com.mealmove.order.service;

import com.mealmove.order.config.ZoneProperties;
import com.mealmove.order.dto.request.CreateZoneRequest;
import com.mealmove.order.dto.request.UpdateZoneRequest;
import com.mealmove.order.dto.response.NearestZoneResponse;
import com.mealmove.order.dto.response.ZoneResponse;
import com.mealmove.order.enums.ZoneCategory;
import com.mealmove.order.model.Zone;
import com.mealmove.order.repository.ZoneRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

/**
 * Looks up zones, decides whether a zone is open now, and finds the nearest zone to a
 * caller-supplied point. Admin methods create, edit and (de)activate zones.
 *
 * <h2>openNow semantics</h2>
 * A zone is open when {@code opens_at <= now < closes_at} in the configured timezone
 * (default {@code Africa/Lagos}). 20:00 on the dot counts as closed. If a zone's
 * {@code opens_at} is later than its {@code closes_at} (an overnight window, like
 * 22:00 - 06:00), the window wraps across midnight — this isn't used today but
 * costs nothing to support.
 *
 * <h2>nearest zone</h2>
 * Haversine distance to every active zone, in metres, using Earth radius 6_371_000.
 * Returned only if the minimum is within {@link ZoneProperties#maxMatchDistanceM()};
 * otherwise {@link OutsideDeliveryAreaException} → 422 OUTSIDE_DELIVERY_AREA.
 */
@Service
@RequiredArgsConstructor
public class ZoneService {

    private static final double EARTH_RADIUS_M = 6_371_000d;

    private final ZoneRepository zoneRepository;
    private final ZoneProperties zoneProperties;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<ZoneResponse> listActive(Optional<ZoneCategory> category) {
        LocalTime now = LocalTime.now(clock);
        List<Zone> zones = category
                .map(zoneRepository::findByActiveTrueAndCategoryOrderByCodeAsc)
                .orElseGet(zoneRepository::findByActiveTrueOrderByCodeAsc);
        return zones.stream().map(z -> toResponse(z, now)).toList();
    }

    /**
     * Loads a zone for order creation, enforcing "exists, active, open now". 409 ZONE_CLOSED
     * covers all three failure modes so the UI only needs one branch ("this zone can't take
     * orders right now") rather than leaking the internal reason.
     */
    @Transactional(readOnly = true)
    public Zone requireOpen(short code) {
        Zone zone = zoneRepository.findById(code).orElseThrow(() ->
                new ZoneClosedException("Zone " + code + " does not exist"));
        if (!zone.isActive()) {
            throw new ZoneClosedException("Zone " + code + " is inactive");
        }
        LocalTime now = LocalTime.now(clock);
        if (!isOpenNow(zone.getOpensAt(), zone.getClosesAt(), now)) {
            throw new ZoneClosedException("Zone " + code + " is closed right now");
        }
        return zone;
    }

    @Transactional(readOnly = true)
    public NearestZoneResponse findNearest(BigDecimal latitude, BigDecimal longitude) {
        double lat = latitude.doubleValue();
        double lng = longitude.doubleValue();
        LocalTime now = LocalTime.now(clock);

        Zone nearest = null;
        double nearestM = Double.MAX_VALUE;
        for (Zone zone : zoneRepository.findByActiveTrueOrderByCodeAsc()) {
            double d = haversineM(lat, lng, zone.getLatitude().doubleValue(), zone.getLongitude().doubleValue());
            if (d < nearestM) {
                nearest = zone;
                nearestM = d;
            }
        }
        if (nearest == null || nearestM > zoneProperties.maxMatchDistanceM()) {
            throw new OutsideDeliveryAreaException(
                    "No delivery zone within " + zoneProperties.maxMatchDistanceM() + "m of this location");
        }
        return new NearestZoneResponse(toResponse(nearest, now), (int) Math.round(nearestM));
    }

    // ---- admin ops ----

    @Transactional
    public ZoneResponse create(CreateZoneRequest request) {
        short code = request.code();
        if (!codeFitsCategory(code, request.category())) {
            throw new ZoneConflictException(
                    "Code " + code + " is outside the range for " + request.category());
        }
        if (zoneRepository.existsById(code)) {
            throw new ZoneConflictException("Zone code " + code + " already exists");
        }
        if (zoneRepository.existsByNameIgnoreCase(request.name())) {
            throw new ZoneConflictException("Zone name '" + request.name() + "' already exists");
        }
        Zone saved = zoneRepository.save(Zone.builder()
                .code(code)
                .name(request.name())
                .category(request.category())
                .latitude(request.latitude())
                .longitude(request.longitude())
                .opensAt(request.opensAt())
                .closesAt(request.closesAt())
                .active(true)
                .build());
        return toResponse(saved, LocalTime.now(clock));
    }

    @Transactional
    public ZoneResponse update(short code, UpdateZoneRequest request) {
        Zone zone = zoneRepository.findById(code).orElseThrow(() -> new ZoneNotFoundException(code));
        if (request.name() != null && !request.name().equalsIgnoreCase(zone.getName())
                && zoneRepository.existsByNameIgnoreCase(request.name())) {
            throw new ZoneConflictException("Zone name '" + request.name() + "' already exists");
        }
        if (request.category() != null && !codeFitsCategory(code, request.category())) {
            throw new ZoneConflictException(
                    "Code " + code + " is outside the range for " + request.category());
        }
        if (request.name()      != null) zone.setName(request.name());
        if (request.category()  != null) zone.setCategory(request.category());
        if (request.latitude()  != null) zone.setLatitude(request.latitude());
        if (request.longitude() != null) zone.setLongitude(request.longitude());
        if (request.opensAt()   != null) zone.setOpensAt(request.opensAt());
        if (request.closesAt()  != null) zone.setClosesAt(request.closesAt());
        return toResponse(zone, LocalTime.now(clock));
    }

    @Transactional
    public ZoneResponse setActive(short code, boolean active) {
        Zone zone = zoneRepository.findById(code).orElseThrow(() -> new ZoneNotFoundException(code));
        zone.setActive(active);
        return toResponse(zone, LocalTime.now(clock));
    }

    // ---- helpers ----

    private ZoneResponse toResponse(Zone z, LocalTime now) {
        return new ZoneResponse(
                z.getCode(), z.getName(), z.getCategory(),
                z.getLatitude(), z.getLongitude(),
                z.getOpensAt(), z.getClosesAt(),
                isOpenNow(z.getOpensAt(), z.getClosesAt(), now),
                z.isActive());
    }

    /** Half-open: {@code opens_at <= now < closes_at}. If opens_at > closes_at the window
     *  wraps past midnight (22:00-06:00 means "open now" at 02:00). */
    static boolean isOpenNow(LocalTime opensAt, LocalTime closesAt, LocalTime now) {
        if (opensAt.equals(closesAt)) return false;                 // zero-length window
        if (opensAt.isBefore(closesAt)) {
            return !now.isBefore(opensAt) && now.isBefore(closesAt);
        }
        // wraps midnight
        return !now.isBefore(opensAt) || now.isBefore(closesAt);
    }

    /** Great-circle distance in metres. */
    public static double haversineM(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double sinDLat = Math.sin(dLat / 2);
        double sinDLon = Math.sin(dLon / 2);
        double a = sinDLat * sinDLat
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * sinDLon * sinDLon;
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_M * c;
    }

    /** Admin rule: new codes must stay inside their category's reserved hundred. */
    static boolean codeFitsCategory(short code, ZoneCategory category) {
        return switch (category) {
            case MAIN_CAMPUS -> code >= 101 && code <= 199;
            case PHASE_II    -> code >= 201 && code <= 299;
            case HOSTEL      -> code >= 301 && code <= 399;
            case OFF_CAMPUS  -> code >= 401 && code <= 499;
        };
    }
}
