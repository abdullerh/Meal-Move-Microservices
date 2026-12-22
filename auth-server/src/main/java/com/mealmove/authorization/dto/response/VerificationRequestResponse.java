package com.mealmove.authorization.dto.response;

import com.mealmove.authorization.dto.DocumentRef;
import com.mealmove.authorization.enums.RequestStatus;
import com.mealmove.authorization.enums.VehicleType;
import com.mealmove.authorization.enums.VerificationLevel;
import com.mealmove.authorization.model.VerificationRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record VerificationRequestResponse(
        UUID id,
        String role,
        VerificationLevel level,
        RequestStatus status,
        List<DocumentRef> documents,
        VehicleType vehicleType,
        Instant createdAt,
        UUID reviewedBy,
        Instant reviewedAt,
        String rejectionReason,
        String reviewerNotes) {

    public static VerificationRequestResponse from(VerificationRequest r) {
        List<DocumentRef> docs = r.getDocuments().stream()
                .map(d -> new DocumentRef(d.getDocType(), d.getStorageKey(), d.getContentType(),
                        d.getSizeBytes(), d.getSha256()))
                .toList();

        return new VerificationRequestResponse(r.getId(), r.getRole().getName(), r.getLevel(), r.getStatus(),
                docs, r.getVehicleType(), r.getCreatedAt(), r.getReviewedBy(), r.getReviewedAt(),
                r.getRejectionReason(), r.getReviewerNotes());
    }
}