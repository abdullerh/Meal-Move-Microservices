package com.mealmove.order.repository;

import com.mealmove.order.model.FeeBand;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FeeBandRepository extends JpaRepository<FeeBand, Short> {
    List<FeeBand> findAllByOrderByMinKmAsc();
}
