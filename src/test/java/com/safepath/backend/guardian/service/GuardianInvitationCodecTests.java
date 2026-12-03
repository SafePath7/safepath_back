package com.safepath.backend.guardian.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.guardian.service.GuardianInvitationCodec.Invitation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GuardianInvitationCodecTests {
    private static final Instant NOW = Instant.parse("2026-12-04T03:00:00.123456Z");

    @Test
    void aCodeIsValidFor24HoursAndCarriesTheInviterAndIssueTime() {
        Invitation invitation = codec("secret", NOW).issue(42);

        assertThat(invitation.expiresAt()).isEqualTo(Instant.parse("2026-12-05T03:00:00.124Z"));
        assertThat(codec("secret", NOW.plus(Duration.ofHours(24)).minusMillis(1)).verify(invitation.code()))
                .satisfies(verified -> {
                    assertThat(verified.inviterId()).isEqualTo(42);
                    // Never before the real issue time, so a revoke just before issuing never blocks the new link.
                    assertThat(verified.issuedAt()).isAfterOrEqualTo(NOW).isBefore(NOW.plusMillis(1));
                });
        assertThatThrownBy(() -> codec("secret", invitation.expiresAt()).verify(invitation.code()))
                .isInstanceOf(ApiException.class).hasMessageContaining("만료");
    }

    @Test
    void aChangedOrForeignCodeIsRejected() {
        String code = codec("secret", NOW).issue(42).code();
        String[] parts = code.split("\\.");

        for (String forged : new String[] {
                "43." + parts[1] + "." + parts[2],
                parts[0] + "." + (Long.parseLong(parts[1]) + 3_600_000) + "." + parts[2],
                parts[0] + "." + parts[1],
                "", "a.b.c", code + "x"}) {
            assertThatThrownBy(() -> codec("secret", NOW).verify(forged))
                    .isInstanceOf(ApiException.class).hasMessageContaining("유효하지 않은");
        }
        assertThatThrownBy(() -> codec("another-server", NOW).verify(code)).isInstanceOf(ApiException.class);
    }

    @Test
    void withoutAConfiguredSecretCodesStillWorkUntilRestart() {
        GuardianInvitationCodec running = new GuardianInvitationCodec("", Clock.fixed(NOW, ZoneOffset.UTC));
        String code = running.issue(7).code();

        assertThat(running.verify(code).inviterId()).isEqualTo(7);
        GuardianInvitationCodec restarted = new GuardianInvitationCodec("", Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> restarted.verify(code)).isInstanceOf(ApiException.class);
    }

    private static GuardianInvitationCodec codec(String secret, Instant now) {
        return new GuardianInvitationCodec(secret, Clock.fixed(now, ZoneOffset.UTC));
    }
}
