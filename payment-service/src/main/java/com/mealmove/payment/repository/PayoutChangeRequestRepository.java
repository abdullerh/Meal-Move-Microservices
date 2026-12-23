package com.mealmove.payment.repository;

import com.mealmove.payment.model.PayoutChangeKind;
import com.mealmove.payment.model.PayoutChangeRequest;
import com.mealmove.payment.model.PayoutChangeStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PayoutChangeRequestRepository extends JpaRepository<PayoutChangeRequest, UUID> {

    List<PayoutChangeRequest> findByAccountIdAndStatusAndKind(UUID accountId,
                                                              PayoutChangeStatus status,
                                                              PayoutChangeKind kind);
}
