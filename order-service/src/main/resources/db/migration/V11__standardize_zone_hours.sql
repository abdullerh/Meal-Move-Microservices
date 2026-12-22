-- Standardise every zone's wall-clock hours to 07:00-22:30 (Africa/Lagos).
-- Previously MAIN_CAMPUS / PHASE_II zones ran 08:00-20:00 and HOSTEL / OFF_CAMPUS
-- zones ran 16:00-23:00; one uniform window is simpler to reason about and to
-- communicate to riders and vendors. Admins can still override a single zone's
-- hours via PATCH /api/v1/zones/{code}.
UPDATE zones SET opens_at = '07:00', closes_at = '22:30';
