package com.mealmove.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;

import com.mealmove.order.model.FeeBand;
import com.mealmove.order.repository.FeeBandRepository;
import com.mealmove.order.repository.PricingSettingsRepository;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PricingServiceTest {

    @Mock FeeBandRepository feeBandRepository;
    @Mock PricingSettingsRepository pricingSettingsRepository;

    PricingService service;

    @BeforeEach
    void setUp() {
        service = new PricingService(feeBandRepository, pricingSettingsRepository);
    }

    // ---- pickBand: band lookup --------------------------------------------------------------

    @Test
    void pickBandZeroKmHitsFirstBand() {
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(threeBandLadder());
        FeeBand band = service.pickBand(new BigDecimal("0.000"));
        assertThat(band.getFee()).isEqualByComparingTo("300");
    }

    @Test
    void pickBandAtExactUpperEdgeMovesToNextBand() {
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(threeBandLadder());
        // Band 1 is [0, 1.000); exactly 1.000 belongs to band 2 [1.000, 3.000).
        FeeBand band = service.pickBand(new BigDecimal("1.000"));
        assertThat(band.getFee()).isEqualByComparingTo("500");
    }

    @Test
    void pickBandInsideBandTwo() {
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(threeBandLadder());
        FeeBand band = service.pickBand(new BigDecimal("1.500"));
        assertThat(band.getFee()).isEqualByComparingTo("500");
    }

    @Test
    void pickBandFallsIntoOpenEndedTail() {
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(threeBandLadder());
        FeeBand band = service.pickBand(new BigDecimal("3.700"));
        assertThat(band.getFee()).isEqualByComparingTo("900");
    }

    // ---- validateBandSet: via deleteBand (simplest trigger) ---------------------------------

    @Test
    void deleteLeavingGapThrowsInvalidFeeBands() {
        // After delete, the set has a gap: [0,1) and [3,inf). The tail is open-ended so the
        // open-ended guard passes; the join guard fires between band 1 and the tail.
        List<FeeBand> after = List.of(
                band((short) 1, "0", "1", "300"),
                band((short) 3, "3", null, "900"));
        when(feeBandRepository.existsById((short) 2)).thenReturn(true);
        doNothing().when(feeBandRepository).deleteById((short) 2);
        doNothing().when(feeBandRepository).flush();
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(after);

        assertThatThrownBy(() -> service.deleteBand((short) 2))
                .isInstanceOf(InvalidFeeBandsException.class)
                .hasMessageContaining("without gaps or overlaps");
    }

    @Test
    void deleteLeavingOverlapThrowsInvalidFeeBands() {
        // Simulate an intermediate overlap: two bands' ranges touch at different seams.
        List<FeeBand> after = List.of(
                band((short) 1, "0", "2", "300"),            // [0, 2)
                band((short) 2, "1", null, "900"));          // [1, inf)  -- overlaps [1,2)
        when(feeBandRepository.existsById((short) 9)).thenReturn(true);
        doNothing().when(feeBandRepository).deleteById(any(Short.class));
        doNothing().when(feeBandRepository).flush();
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(after);

        assertThatThrownBy(() -> service.deleteBand((short) 9))
                .isInstanceOf(InvalidFeeBandsException.class)
                .hasMessageContaining("without gaps or overlaps");
    }

    @Test
    void deleteLastOpenEndedBandThrowsInvalidFeeBands() {
        // All remaining bands have a maxKm; no tail.
        List<FeeBand> after = List.of(
                band((short) 1, "0", "1", "300"),
                band((short) 2, "1", "3", "500"));
        when(feeBandRepository.existsById((short) 3)).thenReturn(true);
        doNothing().when(feeBandRepository).deleteById((short) 3);
        doNothing().when(feeBandRepository).flush();
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(after);

        assertThatThrownBy(() -> service.deleteBand((short) 3))
                .isInstanceOf(InvalidFeeBandsException.class)
                .hasMessageContaining("Exactly one open-ended band");
    }

    @Test
    void deleteFirstBandSoSetDoesNotStartAtZeroThrowsInvalidFeeBands() {
        List<FeeBand> after = List.of(
                band((short) 2, "1", "3", "500"),
                band((short) 3, "3", null, "900"));
        when(feeBandRepository.existsById((short) 1)).thenReturn(true);
        doNothing().when(feeBandRepository).deleteById((short) 1);
        doNothing().when(feeBandRepository).flush();
        when(feeBandRepository.findAllByOrderByMinKmAsc()).thenReturn(after);

        assertThatThrownBy(() -> service.deleteBand((short) 1))
                .isInstanceOf(InvalidFeeBandsException.class)
                .hasMessageContaining("First band must start at 0");
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** [0,1) ₦300, [1,3) ₦500, [3,inf) ₦900. */
    private static List<FeeBand> threeBandLadder() {
        return List.of(
                band((short) 1, "0", "1", "300"),
                band((short) 2, "1", "3", "500"),
                band((short) 3, "3", null, "900"));
    }

    private static FeeBand band(Short id, String min, String max, String fee) {
        return FeeBand.builder()
                .id(id)
                .minKm(new BigDecimal(min))
                .maxKm(max == null ? null : new BigDecimal(max))
                .fee(new BigDecimal(fee))
                .build();
    }
}
