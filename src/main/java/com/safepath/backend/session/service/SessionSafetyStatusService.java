package com.safepath.backend.session.service;

import com.safepath.backend.session.model.SafetyStatus;
import com.safepath.backend.session.store.ActiveSessionStore;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class SessionSafetyStatusService {
    private final ActiveSessionStore sessions;

    public SessionSafetyStatusService(ActiveSessionStore sessions) {
        this.sessions = sessions;
    }

    public SafetyStatus update(UUID sessionId, Long ownerId, SafetyStatus status) {
        if (status == null || status == SafetyStatus.UNKNOWN) {
            throw new IllegalArgumentException("A known safety status is required");
        }
        sessions.updateSafetyStatus(sessionId, ownerId, status)
                .orElseThrow(() -> new NoSuchElementException("Active session not found"));
        return status;
    }
}
