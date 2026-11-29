package com.safepath.backend.route.controller;

import com.safepath.backend.route.deviation.RouteDeviationService;
import com.safepath.backend.route.dto.RouteDeviationResponseRequest;
import com.safepath.backend.user.UserService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/safe-return/sessions")
public class RouteDeviationResponseController {
    private final RouteDeviationService deviationService;
    private final UserService users;

    public RouteDeviationResponseController(RouteDeviationService deviationService, UserService users) {
        this.deviationService = deviationService;
        this.users = users;
    }

    @PostMapping("/{sessionId}/route-deviation-responses")
    public ResponseEntity<Void> respond(@PathVariable UUID sessionId,
            @AuthenticationPrincipal String firebaseUid, @Valid @RequestBody RouteDeviationResponseRequest request) {
        if (firebaseUid == null || firebaseUid.isBlank()) {
            throw new BadCredentialsException("Authenticated Firebase UID is required");
        }
        Long ownerId = users.findUserIdByFirebaseUid(firebaseUid)
                .orElseThrow(() -> new AccessDeniedException("Registered user account is required"));
        deviationService.answer(sessionId, ownerId, request.questionId(), request.answer());
        return ResponseEntity.noContent().build();
    }
}
