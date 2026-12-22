package com.mealmove.vendor.repository;

import com.mealmove.vendor.model.Addon;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface AddonRepository extends JpaRepository<Addon, UUID> {
}
