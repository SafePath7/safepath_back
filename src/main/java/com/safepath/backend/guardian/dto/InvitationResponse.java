package com.safepath.backend.guardian.dto;

import java.time.Instant;

/** The app puts {@code code} into the shared link; it stops working at {@code expiresAt} (24 hours). */
public record InvitationResponse(String code, Instant expiresAt) {}
