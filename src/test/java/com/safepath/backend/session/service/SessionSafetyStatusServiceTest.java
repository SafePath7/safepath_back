package com.safepath.backend.session.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.model.SafetyStatus;
import com.safepath.backend.session.store.ActiveSessionStore;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SessionSafetyStatusServiceTest {
    @Test
    void changesStatusOnExistingSessionAndRejectsInvalidOrEndedSession() {
        var store = new ActiveSessionStore();
        var service = new SessionSafetyStatusService(store);
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now());
        store.saveSession(session);
        for (SafetyStatus status : new SafetyStatus[] { SafetyStatus.RISK_SUSPECTED, SafetyStatus.EMERGENCY, SafetyStatus.SAFE }) {
            assertEquals(status, service.update(session.id(), 1L, status));
            assertSame(session, store.findById(session.id()).orElseThrow());
            assertEquals(status, session.safetyStatus());
        }
        assertThrows(IllegalArgumentException.class, () -> service.update(session.id(), 1L, SafetyStatus.UNKNOWN));
        assertThrows(NoSuchElementException.class, () -> service.update(session.id(), 2L, SafetyStatus.EMERGENCY));
        assertEquals(SafetyStatus.SAFE, session.safetyStatus());
        store.remove(session.id());
        assertThrows(NoSuchElementException.class, () -> service.update(session.id(), 1L, SafetyStatus.EMERGENCY));
    }
}
