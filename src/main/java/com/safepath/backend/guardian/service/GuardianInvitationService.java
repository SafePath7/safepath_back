package com.safepath.backend.guardian.service;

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
 * Invitation link flow: the inviter (user) shares a signed code, and whoever opens it and signs
 * in becomes the inviter's guardian at once, ACCEPTED with every view permission on. That
 * registration is also what makes them a friend in GET /api/friends.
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
     * The caller becomes the guardian of the inviter. Existing pair (row locked):
     * ACCEPTED - nothing changes, so opening the same link again is harmless.
     * PENDING - accepted.
     * REJECTED/REVOKED - reopened and accepted, but only with a link made after that ending:
     * an older link still in the guardian's hands must not undo the inviter's revoke.
     * SUSPENDED - an admin decision an invitation cannot lift, conflict.
     */
    @Transactional
    public RegistrationResponse accept(Actor actor, String code) {
        Verified invitation = codec.verify(code);
        long inviterId = invitation.inviterId();
        if (inviterId == actor.id()) throw ApiException.badRequest("자신이 보낸 초대는 수락할 수 없습니다.");
        if (!repository.memberExists(inviterId)) throw ApiException.notFound("초대한 회원");

        // A concurrent first acceptance may insert the row between these steps; the lock read covers both cases.
        repository.insertIfAbsent(inviterId, actor.id(), UtcTime.now());
        GuardianRegistration registration = repository.findForUpdateByUserIdAndGuardianId(inviterId, actor.id())
                .orElseThrow(() -> new IllegalStateException("Registration missing after insert"));
        switch (registration.getStatus()) {
            case ACCEPTED -> {
                return RegistrationResponse.from(registration);
            }
            case SUSPENDED -> throw ApiException.conflict("관리자에 의해 중지된 등록은 초대로 다시 연결할 수 없습니다.");
            case REJECTED, REVOKED -> {
                if (!UtcTime.toInstant(registration.getUpdatedAt()).isBefore(invitation.issuedAt())) {
                    throw ApiException.conflict("연결이 해제된 뒤에는 새 초대 링크가 필요합니다.");
                }
                registration.reopenAsPending();
            }
            case PENDING -> { }
        }
        registration.changeStatus(RegistrationStatus.ACCEPTED);
        return RegistrationResponse.from(repository.saveAndFlush(registration));
    }
}
