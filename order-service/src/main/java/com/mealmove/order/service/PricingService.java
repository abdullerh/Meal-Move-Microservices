package com.mealmove.order.service;

import com.mealmove.order.dto.request.CreateFeeBandRequest;
import com.mealmove.order.dto.request.UpdateFeeBandRequest;
import com.mealmove.order.dto.request.UpdatePricingSettingsRequest;
import com.mealmove.order.dto.response.FeeBandResponse;
import com.mealmove.order.dto.response.PricingSettingsResponse;
import com.mealmove.order.model.FeeBand;
import com.mealmove.order.model.PricingSettings;
import com.mealmove.order.repository.FeeBandRepository;
import com.mealmove.order.repository.PricingSettingsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Looks up the delivery fee for a distance, computes the clamped service fee, and lets
 * admins edit both. Order fees are snapshotted on the order at creation, so an admin
 * edit here never changes historical orders.
 *
 * <h2>Band semantics</h2>
 * A band covers {@code [minKm, maxKm)}. The band with {@code maxKm == null} is the open-ended
 * tail: it covers {@code [minKm, ∞)}. Exactly one open-ended band is allowed (enforced by a
 * partial unique index in the migration). If an admin leaves a gap, {@link #pickBand} throws
 * {@link NoFeeBandMatchedException} — 409 PRICING_MISCONFIGURED.
 *
 * <h2>Rounding</h2>
 * {@link #computeServiceFee} rounds half-up to whole naira after clamping to the configured
 * min/max. Stored amounts keep the DB column's scale of 2 to leave room for a future
 * sub-naira currency without another migration.
 */
@Service
@RequiredArgsConstructor
public class PricingService {

    private final FeeBandRepository feeBandRepository;
    private final PricingSettingsRepository pricingSettingsRepository;

    @Transactional(readOnly = true)
    public List<FeeBandResponse> listBands() {
        return feeBandRepository.findAllByOrderByMinKmAsc().stream().map(FeeBandResponse::from).toList();
    }

    @Transactional
    public FeeBandResponse createBand(CreateFeeBandRequest request) {
        validateBandRange(request.minKm(), request.maxKm());
        FeeBand saved = feeBandRepository.save(FeeBand.builder()
                .minKm(request.minKm())
                .maxKm(request.maxKm())
                .fee(request.fee())
                .build());
        feeBandRepository.flush();
        validateBandSet();
        return FeeBandResponse.from(saved);
    }

    @Transactional
    public FeeBandResponse updateBand(short id, UpdateFeeBandRequest request) {
        FeeBand band = feeBandRepository.findById(id).orElseThrow(() -> new FeeBandNotFoundException(id));
        BigDecimal newMin = request.minKm() != null ? request.minKm() : band.getMinKm();
        BigDecimal newMax = request.maxKm() != null ? request.maxKm() : band.getMaxKm();
        validateBandRange(newMin, newMax);
        boolean rangeChanged = request.minKm() != null || request.maxKm() != null;
        if (request.minKm() != null) band.setMinKm(request.minKm());
        if (request.maxKm() != null) band.setMaxKm(request.maxKm());
        if (request.fee()   != null) band.setFee(request.fee());
        if (rangeChanged) {
            feeBandRepository.flush();
            validateBandSet();
        }
        return FeeBandResponse.from(band);
    }

    @Transactional
    public void deleteBand(short id) {
        if (!feeBandRepository.existsById(id)) throw new FeeBandNotFoundException(id);
        feeBandRepository.deleteById(id);
        feeBandRepository.flush();
        validateBandSet();
    }

    @Transactional(readOnly = true)
    public PricingSettingsResponse getSettings() {
        return PricingSettingsResponse.from(loadSettings());
    }

    @Transactional
    public PricingSettingsResponse updateSettings(UpdatePricingSettingsRequest request) {
        PricingSettings s = loadSettings();
        BigDecimal newMin = request.serviceFeeMin() != null ? request.serviceFeeMin() : s.getServiceFeeMin();
        BigDecimal newMax = request.serviceFeeMax() != null ? request.serviceFeeMax() : s.getServiceFeeMax();
        if (newMax.compareTo(newMin) < 0) {
            throw new PricingConflictException("serviceFeeMax must be >= serviceFeeMin");
        }
        if (request.serviceFeeRate() != null) s.setServiceFeeRate(request.serviceFeeRate());
        if (request.serviceFeeMin()  != null) s.setServiceFeeMin(request.serviceFeeMin());
        if (request.serviceFeeMax()  != null) s.setServiceFeeMax(request.serviceFeeMax());
        return PricingSettingsResponse.from(s);
    }

    // ---- used by order creation ----

    /** Fee for a straight-line distance. Open-ended band matches when distance >= its minKm. */
    @Transactional(readOnly = true)
    public FeeBand pickBand(BigDecimal distanceKm) {
        for (FeeBand band : feeBandRepository.findAllByOrderByMinKmAsc()) {
            boolean minOk = distanceKm.compareTo(band.getMinKm()) >= 0;
            boolean maxOk = band.getMaxKm() == null || distanceKm.compareTo(band.getMaxKm()) < 0;
            if (minOk && maxOk) return band;
        }
        throw new NoFeeBandMatchedException(distanceKm);
    }

    /** Service fee = rate * subtotal, clamped to [min, max], rounded half-up to whole naira. */
    @Transactional(readOnly = true)
    public BigDecimal computeServiceFee(BigDecimal foodSubtotal) {
        PricingSettings s = loadSettings();
        BigDecimal raw = foodSubtotal.multiply(s.getServiceFeeRate());
        BigDecimal clamped = raw.max(s.getServiceFeeMin()).min(s.getServiceFeeMax());
        return clamped.setScale(0, RoundingMode.HALF_UP).setScale(2, RoundingMode.UNNECESSARY);
    }

    // ---- helpers ----

    private PricingSettings loadSettings() {
        return pricingSettingsRepository.findById(PricingSettings.SINGLETON_ID).orElseThrow(() ->
                new IllegalStateException("pricing_settings row missing - V8 migration did not seed it"));
    }

    private void validateBandRange(BigDecimal minKm, BigDecimal maxKm) {
        if (maxKm != null && maxKm.compareTo(minKm) <= 0) {
            throw new PricingConflictException("maxKm must be greater than minKm");
        }
    }

    /**
     * Enforces that the entire fee_bands table is a contiguous, non-overlapping cover of
     * [0, infinity) with exactly one open-ended tail. Call after any mutation. Throws
     * {@link InvalidFeeBandsException} to roll the surrounding transaction back, so no
     * invalid band set ever persists.
     */
    private void validateBandSet() {
        List<FeeBand> bands = feeBandRepository.findAllByOrderByMinKmAsc();
        if (bands.isEmpty()) {
            throw new InvalidFeeBandsException("fee_bands cannot be empty");
        }
        if (bands.get(0).getMinKm().compareTo(BigDecimal.ZERO) != 0) {
            throw new InvalidFeeBandsException("First band must start at 0 km (got "
                    + bands.get(0).getMinKm() + ")");
        }
        long openEnded = bands.stream().filter(b -> b.getMaxKm() == null).count();
        if (openEnded != 1) {
            throw new InvalidFeeBandsException("Exactly one open-ended band (maxKm = null) is required; found "
                    + openEnded);
        }
        if (bands.get(bands.size() - 1).getMaxKm() != null) {
            throw new InvalidFeeBandsException("The open-ended band must be the last band by minKm");
        }
        for (int i = 0; i < bands.size() - 1; i++) {
            FeeBand prev = bands.get(i);
            FeeBand next = bands.get(i + 1);
            if (prev.getMaxKm() == null || prev.getMaxKm().compareTo(next.getMinKm()) != 0) {
                throw new InvalidFeeBandsException("Bands must join without gaps or overlaps; band "
                        + prev.getId() + " ends at " + prev.getMaxKm()
                        + " but band " + next.getId() + " starts at " + next.getMinKm());
            }
        }
    }
}
