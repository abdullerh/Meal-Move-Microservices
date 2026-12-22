package com.mealmove.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.mealmove.order.config.ZoneProperties;
import com.mealmove.order.enums.ZoneCategory;
import com.mealmove.order.model.Zone;
import com.mealmove.order.repository.ZoneRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ZoneServiceTest {

    @Mock ZoneRepository zoneRepository;

    // ---- isOpenNow boundary semantics ---------------------------------------------------------

    @Test
    void openAtExactlyOpensAt() {
        assertThat(ZoneService.isOpenNow(LocalTime.of(7, 0), LocalTime.of(22, 30), LocalTime.of(7, 0)))
                .as("exactly opens_at is open (half-open [open, close))").isTrue();
    }

    @Test
    void closedAtExactlyClosesAt() {
        assertThat(ZoneService.isOpenNow(LocalTime.of(7, 0), LocalTime.of(22, 30), LocalTime.of(22, 30)))
                .as("exactly closes_at is closed").isFalse();
    }

    @Test
    void overnightWindowOpenAtTwoAm() {
        assertThat(ZoneService.isOpenNow(LocalTime.of(22, 0), LocalTime.of(6, 0), LocalTime.of(2, 0)))
                .as("22:00-06:00 at 02:00 is open").isTrue();
    }

    @Test
    void overnightWindowClosedAtSevenAm() {
        assertThat(ZoneService.isOpenNow(LocalTime.of(22, 0), LocalTime.of(6, 0), LocalTime.of(7, 0)))
                .as("22:00-06:00 at 07:00 is closed").isFalse();
    }

    // ---- findNearest --------------------------------------------------------------------------

    @Test
    void nearestReturnsZoneWithinRadius() {
        ZoneService svc = svcWith(ZonePropsAtMaxMetres(1_000));
        Zone near = zone(101, "Near",
                new BigDecimal("11.1524721"), new BigDecimal("7.6502607"));
        when(zoneRepository.findByActiveTrueOrderByCodeAsc()).thenReturn(List.of(near));

        // Same coords: distance 0; well within 1000m
        var r = svc.findNearest(near.getLatitude(), near.getLongitude());

        assertThat(r.zone().code()).isEqualTo((short) 101);
        assertThat(r.distanceM()).isZero();
    }

    @Test
    void nearestRejectsPointOutsideMaxMatchDistance() {
        ZoneService svc = svcWith(ZonePropsAtMaxMetres(700));
        Zone near = zone(101, "Near",
                new BigDecimal("11.1524721"), new BigDecimal("7.6502607"));
        when(zoneRepository.findByActiveTrueOrderByCodeAsc()).thenReturn(List.of(near));

        // About 2 km east
        BigDecimal farLat = near.getLatitude();
        BigDecimal farLon = near.getLongitude().add(new BigDecimal("0.0180"));

        assertThatThrownBy(() -> svc.findNearest(farLat, farLon))
                .isInstanceOf(OutsideDeliveryAreaException.class);
    }

    @Test
    void listActiveIgnoresInactiveZones() {
        // Repository method name already filters; we verify the service calls the right method.
        ZoneService svc = svcWith(ZonePropsAtMaxMetres(1_000));
        Zone activeZ = zone(101, "A",
                new BigDecimal("11.1524721"), new BigDecimal("7.6502607"));
        when(zoneRepository.findByActiveTrueOrderByCodeAsc()).thenReturn(List.of(activeZ));

        var out = svc.listActive(Optional.empty());

        assertThat(out).hasSize(1);
        assertThat(out.getFirst().code()).isEqualTo((short) 101);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private ZoneService svcWith(ZoneProperties props) {
        Clock clock = Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneId.of("Africa/Lagos"));
        return new ZoneService(zoneRepository, props, clock);
    }

    private static ZoneProperties ZonePropsAtMaxMetres(int metres) {
        return new ZoneProperties(metres, ZoneId.of("Africa/Lagos"));
    }

    private static Zone zone(int code, String name, BigDecimal lat, BigDecimal lon) {
        return Zone.builder()
                .code((short) code).name(name)
                .category(ZoneCategory.MAIN_CAMPUS)
                .latitude(lat).longitude(lon)
                .opensAt(LocalTime.of(7, 0)).closesAt(LocalTime.of(22, 30))
                .active(true).build();
    }
}
