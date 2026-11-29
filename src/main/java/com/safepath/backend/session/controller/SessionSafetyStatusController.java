package com.safepath.backend.session.controller;

import com.safepath.backend.session.model.SafetyStatus;
import com.safepath.backend.session.service.SessionSafetyStatusService;
import com.safepath.backend.user.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.access.AccessDeniedException;

@RestController
@RequestMapping("/api/internal/sessions")
public class SessionSafetyStatusController {
    private final SessionSafetyStatusService service;
    private final UserService userService;

    public SessionSafetyStatusController(SessionSafetyStatusService service, UserService userService) {
        this.service = service;
        this.userService = userService;
    }

    public record Request(@NotNull SafetyStatus safetyStatus) { }
    public record Response(UUID sessionId, SafetyStatus safetyStatus) { }

    @PatchMapping("/{sessionId}/safety-status")
    public Response update(@PathVariable UUID sessionId, @AuthenticationPrincipal String firebaseUid,
            @Valid @RequestBody Request request) {
        if (firebaseUid == null || firebaseUid.isBlank()) {
            throw new BadCredentialsException("Authenticated Firebase UID is required");
        }
        Long ownerId = userService.findUserIdByFirebaseUid(firebaseUid)
                .orElseThrow(() -> new AccessDeniedException("Registered user account is required"));
        return new Response(sessionId, service.update(sessionId, ownerId, request.safetyStatus()));
    }
}
