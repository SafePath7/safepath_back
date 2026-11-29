package com.safepath.backend.session.model;

import com.safepath.backend.session.dto.SelectedRoute;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public final class ActiveSession {
    private final UUID id;
    private final Long userId;
    private final Instant startedAt;
    private volatile SelectedRoute selectedRoute;
    private volatile SafetyStatus safetyStatus;

    public ActiveSession(UUID id, Long userId, Instant startedAt) {
        this(id, userId, startedAt, null, SafetyStatus.SAFE);
    }

    public ActiveSession(UUID id, Long userId, Instant startedAt, SelectedRoute selectedRoute) {
        this(id, userId, startedAt, selectedRoute, SafetyStatus.SAFE);
    }

    public ActiveSession(UUID id, Long userId, Instant startedAt, SelectedRoute selectedRoute, SafetyStatus safetyStatus) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.userId = Objects.requireNonNull(userId, "userId must not be null");
        this.startedAt = Objects.requireNonNull(startedAt, "startedAt must not be null");
        this.selectedRoute = selectedRoute;
        this.safetyStatus = Objects.requireNonNull(safetyStatus, "safetyStatus must not be null");
    }

    public UUID id() { return id; }
    public Long userId() { return userId; }
    public Instant startedAt() { return startedAt; }
    public SelectedRoute selectedRoute() { return selectedRoute; }
    public SafetyStatus safetyStatus() { return safetyStatus; }

    public void updateSelectedRoute(SelectedRoute selectedRoute) {
        this.selectedRoute = Objects.requireNonNull(selectedRoute, "selectedRoute must not be null");
    }

    public void updateSafetyStatus(SafetyStatus status) {
        this.safetyStatus = Objects.requireNonNull(status, "safetyStatus must not be null");
    }
}
