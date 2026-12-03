package com.safepath.backend.guardian.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.safepath.backend.common.exception.ApiException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Invitation codes are signed, not stored: "{inviterId}.{expiresAtEpochMilli}.{HMAC-SHA256}".
 * The server trusts a code only if its signature matches and it has not expired, so no table
 * is needed and codes survive restarts. A code can be used by anyone holding it until it
 * expires; the inviter removes an unwanted guardian with the existing revoke API.
 */
@Component
public class GuardianInvitationCodec {
    static final Duration VALIDITY = Duration.ofHours(24);
    private static final Logger log = LoggerFactory.getLogger(GuardianInvitationCodec.class);
    private static final String ALGORITHM = "HmacSHA256";
    private static final String INVALID = "유효하지 않은 초대 링크입니다.";
    private static final String EXPIRED = "만료된 초대 링크입니다. 초대한 사람에게 새 링크를 요청해 주세요.";

    private final SecretKeySpec key;
    private final Clock clock;

    @Autowired
    public GuardianInvitationCodec(@Value("${safepath.guardian.invitation.secret:}") String secret) {
        this(secret, Clock.systemUTC());
    }

    GuardianInvitationCodec(String secret, Clock clock) {
        this.key = new SecretKeySpec(keyBytes(secret), ALGORITHM);
        this.clock = clock;
    }

    public record Invitation(String code, Instant expiresAt) {}

    /** What a valid code proves: who invited, and when the link was made. */
    public record Verified(long inviterId, Instant issuedAt) {}

    public Invitation issue(long inviterId) {
        // Rounded up, so the issue time read back from the code is never before the real one.
        Instant exact = clock.instant().plus(VALIDITY);
        Instant expiresAt = exact.truncatedTo(ChronoUnit.MILLIS);
        if (expiresAt.isBefore(exact)) expiresAt = expiresAt.plusMillis(1);
        String payload = inviterId + "." + expiresAt.toEpochMilli();
        return new Invitation(payload + "." + sign(payload), expiresAt);
    }

    /** Throws 400 for a forged, malformed or expired code. */
    public Verified verify(String code) {
        String[] parts = code == null ? new String[0] : code.split("\\.", -1);
        if (parts.length != 3) throw ApiException.badRequest(INVALID);
        String payload = parts[0] + "." + parts[1];
        byte[] expected = sign(payload).getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, parts[2].getBytes(StandardCharsets.US_ASCII))) {
            throw ApiException.badRequest(INVALID);
        }
        long inviterId;
        long expiresAt;
        try {
            inviterId = Long.parseLong(parts[0]);
            expiresAt = Long.parseLong(parts[1]);
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest(INVALID);
        }
        if (clock.millis() >= expiresAt) throw ApiException.badRequest(EXPIRED);
        return new Verified(inviterId, Instant.ofEpochMilli(expiresAt).minus(VALIDITY));
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            byte[] signature = mac.doFinal(payload.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HmacSHA256 is unavailable", exception);
        }
    }

    private static byte[] keyBytes(String secret) {
        if (secret != null && !secret.isBlank()) return secret.getBytes(StandardCharsets.UTF_8);
        // Without a configured secret the server still starts, but its links stop working on restart.
        log.warn("safepath.guardian.invitation.secret is not set; invitation links are valid only until restart");
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return random;
    }
}
