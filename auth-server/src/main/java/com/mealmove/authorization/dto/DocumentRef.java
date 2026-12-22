package com.mealmove.authorization.dto;

import com.mealmove.authorization.enums.DocumentType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * References a file already uploaded to object storage (not built yet - a presigned-URL upload
 * endpoint comes later). This only records where it lives and what it is.
 */
public record DocumentRef(
        @NotNull DocumentType docType,
        @NotBlank @Size(max = 300) String storageKey,
        @NotBlank @Size(max = 100) String contentType,
        @Positive long sizeBytes,
        @NotBlank @Size(min = 64, max = 64) String sha256) {
}