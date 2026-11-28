package com.safepath.backend.risk.dto;

import java.time.LocalDateTime;
import java.util.UUID;

import com.safepath.backend.risk.entity.RiskSessionSnapshot;

public record AdminRiskSessionDetailResponse(UUID sessionId, long userId, LocalDateTime startedAt,
        LocalDateTime endedAt, String sessionStatus, RiskSessionHistoryPageResponse<RiskEventDetailResponse> events) {
    public static AdminRiskSessionDetailResponse from(RiskSessionSnapshot session,
            RiskSessionHistoryPageResponse<RiskEventDetailResponse> events) {
        return new AdminRiskSessionDetailResponse(session.getId(), session.getUserId(), session.getStartedAt(),
                session.getEndedAt(), session.getStatus(), events);
    }
}
