package com.mealmove.order.repository;

import com.mealmove.order.enums.ZoneCategory;
import com.mealmove.order.model.Zone;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ZoneRepository extends JpaRepository<Zone, Short> {
    List<Zone> findByActiveTrueOrderByCodeAsc();
    List<Zone> findByActiveTrueAndCategoryOrderByCodeAsc(ZoneCategory category);
    boolean existsByNameIgnoreCase(String name);
}
