package com.mealmove.order.repository;

import com.mealmove.order.model.PricingSettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PricingSettingsRepository extends JpaRepository<PricingSettings, Short> {
}
