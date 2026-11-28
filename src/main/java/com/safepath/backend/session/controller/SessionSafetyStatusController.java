package com.safepath.backend.session.controller;

import com.safepath.backend.session.model.SafetyStatus;
import com.safepath.backend.session.service.SessionSafetyStatusService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/internal/sessions")
public class SessionSafetyStatusController {
    private final SessionSafetyStatusService service;

    public SessionSafetyStatusController(SessionSafetyStatusService service) {
        this.service = service;
    }

    public record Request(@NotNull SafetyStatus safetyStatus) { }
    public record Response(UUID sessionId, SafetyStatus safetyStatus) { }

    @PatchMapping("/{sessionId}/safety-status")
    public Response update(@PathVariable UUID sessionId, @Valid @RequestBody Request request) {
        return new Response(sessionId, service.update(sessionId, request.safetyStatus()));
    }
}
