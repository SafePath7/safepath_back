package com.safepath.backend.risk.dto;

import java.time.LocalDateTime;
import java.util.UUID;

import com.safepath.backend.risk.entity.RiskSessionSnapshot;

public record AdminRiskSessionSummaryResponse(UUID sessionId, long userId, LocalDateTime startedAt,
        LocalDateTime endedAt, String sessionStatus) {
    public static AdminRiskSessionSummaryResponse from(RiskSessionSnapshot session) {
        return new AdminRiskSessionSummaryResponse(session.getId(), session.getUserId(), session.getStartedAt(),
                session.getEndedAt(), session.getStatus());
    }
}
