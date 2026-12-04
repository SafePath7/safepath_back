package com.safepath.backend.guardian.service;

import java.time.LocalDateTime;
import java.util.List;

import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.common.util.UtcTime;
import com.safepath.backend.guardian.dto.InvitationResponse;
import com.safepath.backend.guardian.dto.RegistrationResponse;
import com.safepath.backend.guardian.entity.GuardianRegistration;
import com.safepath.backend.guardian.entity.RegistrationStatus;
import com.safepath.backend.guardian.repository.GuardianRegistrationRepository;
import com.safepath.backend.guardian.service.GuardianInvitationCodec.Invitation;
import com.safepath.backend.guardian.service.GuardianInvitationCodec.Verified;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Invitation link flow: the inviter shares a signed code, and whoever opens it and signs in
 * becomes the inviter's friend at once. Friends are two ACCEPTED registrations, one in each
 * direction, so each may pick the other in GET /api/friends and the session start check
 * (hasGuardianPermission for the session owner) passes for either of them without change.
 * Who watches whom is decided per safe-return session by the guardians its owner selects.
 */
@Service
public class GuardianInvitationService {
    private final GuardianRegistrationRepository repository;
    private final GuardianInvitationCodec codec;

    public GuardianInvitationService(GuardianRegistrationRepository repository, GuardianInvitationCodec codec) {
        this.repository = repository;
        this.codec = codec;
    }

    public InvitationResponse issue(Actor actor) {
        Invitation invitation = codec.issue(actor.id());
        return new InvitationResponse(invitation.code(), invitation.expiresAt());
    }

    /**
     * Makes the caller and the inviter friends: both directions end up ACCEPTED. Each existing
     * direction (rows locked):
     * ACCEPTED - kept as it is, so opening the same link again is harmless.
     * PENDING - accepted.
     * REJECTED/REVOKED - reopened and accepted, but only with a link made after that ending:
     * an older link still in someone's hands must not undo a revoke.
     * SUSPENDED (either direction) - an admin decision an invitation cannot lift, conflict.
     * Returns the inviter-to-caller direction (the caller as the inviter's guardian).
     */
    @Transactional
    public RegistrationResponse accept(Actor actor, String code) {
        Verified invitation = codec.verify(code);
        long inviterId = invitation.inviterId();
        if (inviterId == actor.id()) throw ApiException.badRequest("자신이 보낸 초대는 수락할 수 없습니다.");
        if (!repository.memberExists(inviterId)) throw ApiException.notFound("초대한 회원");

        // Missing directions are inserted in a fixed member order, so two members accepting each
        // other's links at the same moment wait for each other instead of deadlocking.
        long low = Math.min(inviterId, actor.id());
        long high = Math.max(inviterId, actor.id());
        LocalDateTime now = UtcTime.now();
        repository.insertIfAbsent(low, high, now);
        repository.insertIfAbsent(high, low, now);
        List<GuardianRegistration> both = repository.findBothDirectionsForUpdate(inviterId, actor.id());
        if (both.stream().anyMatch(row -> row.getStatus() == RegistrationStatus.SUSPENDED)) {
            throw ApiException.conflict("관리자에 의해 중지된 등록은 초대로 다시 연결할 수 없습니다.");
        }
        for (GuardianRegistration row : both) {
            if ((row.getStatus() == RegistrationStatus.REJECTED || row.getStatus() == RegistrationStatus.REVOKED)
                    && !UtcTime.toInstant(row.getUpdatedAt()).isBefore(invitation.issuedAt())) {
                throw ApiException.conflict("연결이 해제된 뒤에는 새 초대 링크가 필요합니다.");
            }
        }
        GuardianRegistration toCaller = null;
        for (GuardianRegistration row : both) {
            GuardianRegistration saved = connect(row);
            if (saved.getUserId() == inviterId) toCaller = saved;
        }
        return RegistrationResponse.from(toCaller);
    }

    private GuardianRegistration connect(GuardianRegistration registration) {
        if (registration.getStatus() == RegistrationStatus.ACCEPTED) return registration;
        if (registration.getStatus() != RegistrationStatus.PENDING) registration.reopenAsPending();
        registration.changeStatus(RegistrationStatus.ACCEPTED);
        return repository.saveAndFlush(registration);
    }
}
