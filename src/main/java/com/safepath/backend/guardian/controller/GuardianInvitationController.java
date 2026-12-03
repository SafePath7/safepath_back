package com.safepath.backend.guardian.controller;

import jakarta.validation.Valid;

import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.guardian.dto.InvitationAcceptRequest;
import com.safepath.backend.guardian.dto.InvitationResponse;
import com.safepath.backend.guardian.dto.RegistrationResponse;
import com.safepath.backend.guardian.service.GuardianInvitationService;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Both sides are taken from their verified Firebase tokens; the client sends no member ID. */
@RestController
@RequestMapping("/api/guardian-invitations")
public class GuardianInvitationController {
    private final GuardianInvitationService service;
    private final CurrentUser users;

    public GuardianInvitationController(GuardianInvitationService service, CurrentUser users) {
        this.service = service;
        this.users = users;
    }

    /** The caller invites a guardian; the app shares the returned code through KakaoTalk. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InvitationResponse issue(Authentication auth) {
        return service.issue(users.resolve(auth));
    }

    /** The caller, signed in from the shared link, becomes the inviter's accepted guardian. */
    @PostMapping("/accept")
    public RegistrationResponse accept(Authentication auth, @Valid @RequestBody InvitationAcceptRequest request) {
        return service.accept(users.resolve(auth), request.code());
    }
}
