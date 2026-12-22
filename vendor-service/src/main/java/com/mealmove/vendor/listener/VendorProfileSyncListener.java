package com.mealmove.vendor.listener;

import com.mealmove.vendor.enums.TrustLevel;
import com.mealmove.vendor.event.UserRoleChangedEvent;
import com.mealmove.vendor.model.VendorProfile;
import com.mealmove.vendor.repository.VendorProfileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps vendor_profiles (the trust badge) in sync with Auth's approval decisions.
 * Receives role grant events from Auth over Kafka.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VendorProfileSyncListener {

    private final VendorProfileRepository vendorProfileRepository;

    @KafkaListener(topics = "user-role-changed", groupId = "vendor-service")
    @Transactional
    public void onUserRoleChanged(UserRoleChangedEvent event) {
        if (!"VENDOR".equals(event.roleName()) || !"GRANTED".equals(event.action())) {
            return;   // only vendor grants matter here; revocations and other roles are ignored
        }
        if (event.level() == null) {
            log.warn("UserRoleChanged for VENDOR had no level - skipping sync for user {}", event.userId());
            return;
        }

        VendorProfile profile = vendorProfileRepository.findById(event.userId())
                .orElseGet(() -> VendorProfile.builder().userId(event.userId()).build());
        profile.setTrustLevel(TrustLevel.valueOf(event.level()));
        profile.setGrantedAt(event.occurredAt());
        vendorProfileRepository.save(profile);

        log.info("Synced vendor_profiles for user {} at level {}", event.userId(), event.level());
    }
}
