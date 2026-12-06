package com.safepath.backend.risk.notification;

import java.util.UUID;

/**
 * Integration boundary owned by the risk module, not a notification implementation.
 * TeamRiskEventUpdateNotifier delegates to the teammate's existing service.
 * Recipient selection and delivery belong to that service.
 */
@FunctionalInterface
public interface RiskEventUpdateNotifier {
    void notifyRiskEventUpdate(long userId, UUID sessionId, String eventType);
}
