package com.safepath.backend.risk.dto;

import java.time.LocalDateTime;
import java.util.UUID;

import com.safepath.backend.risk.entity.RiskSessionSnapshot;

public record RiskSessionSummaryResponse(UUID sessionId, LocalDateTime startedAt, LocalDateTime endedAt,
        String sessionStatus) {
    public static RiskSessionSummaryResponse from(RiskSessionSnapshot session) {
        return new RiskSessionSummaryResponse(session.getId(), session.getStartedAt(), session.getEndedAt(),
                session.getStatus());
    }
}
