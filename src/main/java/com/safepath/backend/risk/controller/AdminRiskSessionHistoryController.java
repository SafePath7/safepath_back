package com.safepath.backend.risk.controller;

import java.util.UUID;

import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.risk.dto.AdminRiskSessionDetailResponse;
import com.safepath.backend.risk.dto.AdminRiskSessionSummaryResponse;
import com.safepath.backend.risk.dto.RiskSessionHistoryPageResponse;
import com.safepath.backend.risk.service.AdminRiskSessionDeletionService;
import com.safepath.backend.risk.service.AdminRiskSessionHistoryService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.context.annotation.Lazy;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/safe-return/sessions")
public class AdminRiskSessionHistoryController {
    private final CurrentUser currentUser;
    private final AdminRiskSessionHistoryService history;

    private final AdminRiskSessionDeletionService deletion;

    public AdminRiskSessionHistoryController(CurrentUser currentUser, AdminRiskSessionHistoryService history,
            @Lazy AdminRiskSessionDeletionService deletion) {
        this.currentUser = currentUser;
        this.history = history;
        this.deletion = deletion;
    }

    @GetMapping
    public RiskSessionHistoryPageResponse<AdminRiskSessionSummaryResponse> getAllSessions(
            Authentication authentication,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return history.getAllSessions(currentUser.resolve(authentication), page, size);
    }

    @GetMapping("/{sessionId}")
    public AdminRiskSessionDetailResponse getAdminSessionDetail(
            Authentication authentication, @PathVariable UUID sessionId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return history.getAdminSessionDetail(currentUser.resolve(authentication), sessionId, page, size);
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> deleteSession(Authentication authentication, @PathVariable UUID sessionId) {
        deletion.deleteSession(currentUser.resolve(authentication), sessionId);
        return ResponseEntity.noContent().build();
    }
}
