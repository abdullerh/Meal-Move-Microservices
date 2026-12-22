package com.mealmove.vendor.repository;

import com.mealmove.vendor.model.MenuItemVariant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface MenuItemVariantRepository extends JpaRepository<MenuItemVariant, UUID> {
}
