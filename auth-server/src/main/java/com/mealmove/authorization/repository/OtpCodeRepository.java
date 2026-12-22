package com.mealmove.authorization.repository;

import com.mealmove.authorization.enums.OtpChannel;
import com.mealmove.authorization.model.OtpCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface OtpCodeRepository extends JpaRepository<OtpCode, UUID> {

    Optional<OtpCode> findFirstByUserIdAndChannelAndConsumedAtIsNullOrderByCreatedAtDesc(
            UUID userId, OtpChannel channel);

    long countByUserIdAndChannelAndCreatedAtAfter(UUID userId, OtpChannel channel, Instant since);

    /** Used by the cleanup job: a code is disposable once it's been consumed, or once it expires. */
    @Modifying
    @Query("delete from OtpCode o where o.consumedAt is not null or o.expiresAt < :now")
    int deleteUsedOrExpired(@Param("now") Instant now);
}