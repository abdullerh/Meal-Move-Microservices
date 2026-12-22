package com.mealmove.authorization.service;

import com.mealmove.authorization.dto.request.ApproveRequest;
import com.mealmove.authorization.dto.ClientInfo;
import com.mealmove.authorization.dto.request.RejectRequest;
import com.mealmove.authorization.dto.request.SubmitVerificationRequest;
import com.mealmove.authorization.dto.response.VerificationRequestResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.UUID;

public interface VerificationService {

    /** An ACTIVE user applies for VENDOR or RIDER. */
    VerificationRequestResponse submit(UUID userId, SubmitVerificationRequest request, ClientInfo client);

    List<VerificationRequestResponse> myRequests(UUID userId);

    /** Admin review queue, oldest first. */
    Page<VerificationRequestResponse> pendingQueue(Pageable pageable);

    /** Approving grants the role and writes the audit trail. */
    VerificationRequestResponse approve(UUID adminId, UUID requestId, ApproveRequest request);

    VerificationRequestResponse reject(UUID adminId, UUID requestId, RejectRequest request);
}