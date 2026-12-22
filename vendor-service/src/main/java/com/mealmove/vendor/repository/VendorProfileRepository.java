package com.mealmove.vendor.repository;

import com.mealmove.vendor.model.VendorProfile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface VendorProfileRepository extends JpaRepository<VendorProfile, UUID> {
}
