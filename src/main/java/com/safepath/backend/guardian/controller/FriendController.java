package com.safepath.backend.guardian.controller;

import java.util.List;

import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.guardian.dto.FriendResponse;
import com.safepath.backend.guardian.service.GuardianRegistrationService;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/friends")
public class FriendController {
    private final GuardianRegistrationService service;
    private final CurrentUser users;

    public FriendController(GuardianRegistrationService service, CurrentUser users) {
        this.service = service;
        this.users = users;
    }

    /** The caller comes from the verified Firebase token; the client sends no member ID. */
    @GetMapping
    public List<FriendResponse> listFriends(Authentication auth) {
        return service.listFriends(users.resolve(auth));
    }
}
