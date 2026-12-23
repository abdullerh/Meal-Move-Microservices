package com.mealmove.payment.repository;

import com.mealmove.payment.model.ProcessedWebhook;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProcessedWebhookRepository extends JpaRepository<ProcessedWebhook, String> {
    boolean existsByDedupeKey(String dedupeKey);
}
