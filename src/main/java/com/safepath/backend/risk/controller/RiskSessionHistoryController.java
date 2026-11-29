package com.safepath.backend.risk.controller;

import java.util.UUID;

import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.risk.dto.RiskSessionDetailResponse;
import com.safepath.backend.risk.dto.RiskSessionHistoryPageResponse;
import com.safepath.backend.risk.dto.RiskSessionSummaryResponse;
import com.safepath.backend.risk.service.RiskSessionHistoryService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/safe-return/sessions")
public class RiskSessionHistoryController {
    private final CurrentUser currentUser;
    private final RiskSessionHistoryService history;

    public RiskSessionHistoryController(CurrentUser currentUser, RiskSessionHistoryService history) {
        this.currentUser = currentUser;
        this.history = history;
    }

    @GetMapping("/history")
    public RiskSessionHistoryPageResponse<RiskSessionSummaryResponse> getMySessionHistory(
            Authentication authentication,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return history.getMySessionHistory(currentUser.resolve(authentication).id(), page, size);
    }

    @GetMapping("/{sessionId}")
    public RiskSessionDetailResponse getSessionDetail(Authentication authentication, @PathVariable UUID sessionId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return history.getSessionDetail(currentUser.resolve(authentication).id(), sessionId, page, size);
    }
}
