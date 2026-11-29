package com.safepath.backend.route.deviation;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Access is serialized by the owning RouteDeviationService. */
final class RouteDeviationStore {
    private final Map<UUID, RouteDeviationState> states = new HashMap<>();

    RouteDeviationState getOrCreate(UUID sessionId) {
        return states.computeIfAbsent(sessionId, ignored -> new RouteDeviationState());
    }

    RouteDeviationState find(UUID sessionId) {
        return states.get(sessionId);
    }

    void removeIf(Predicate<UUID> predicate) {
        states.keySet().removeIf(predicate);
    }
}
