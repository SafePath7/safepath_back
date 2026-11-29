package com.safepath.backend.guardian.event;

/**
 * A guardian lost the LOCATION permission for a user: the permission was turned off, or an
 * accepted registration was revoked or suspended. It is published inside the changing
 * transaction, so listen with {@code @TransactionalEventListener} (default phase AFTER_COMMIT):
 * the listener then runs only after the change is committed and never for a rolled-back one.
 */
public record GuardianAccessChangedEvent(long userId, long guardianId, Reason reason) {
    public enum Reason { LOCATION_REMOVED, REVOKED, SUSPENDED }
}
