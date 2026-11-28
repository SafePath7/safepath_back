package com.safepath.backend.risk.service;

import java.util.UUID;

import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.risk.dto.AdminRiskSessionDetailResponse;
import com.safepath.backend.risk.dto.AdminRiskSessionSummaryResponse;
import com.safepath.backend.risk.dto.RiskEventDetailResponse;
import com.safepath.backend.risk.dto.RiskSessionHistoryPageResponse;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.repository.RiskSessionSnapshotRepository;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AdminRiskSessionHistoryService {
    private static final Sort SESSION_SORT = Sort.by(Sort.Direction.DESC, "startedAt", "id");

    private final RiskSessionSnapshotRepository sessions;
    private final RiskEventRepository events;

    public AdminRiskSessionHistoryService(RiskSessionSnapshotRepository sessions, RiskEventRepository events) {
        this.sessions = sessions;
        this.events = events;
    }

    public RiskSessionHistoryPageResponse<AdminRiskSessionSummaryResponse> getAllSessions(Actor actor, int page, int size) {
        actor.requireAdmin();
        validatePage(page, size);
        var result = sessions.findAll(PageRequest.of(page, size, SESSION_SORT))
                .map(AdminRiskSessionSummaryResponse::from);
        return new RiskSessionHistoryPageResponse<>(result.getContent(), result.hasNext());
    }

    public AdminRiskSessionDetailResponse getAdminSessionDetail(Actor actor, UUID sessionId, int page, int size) {
        actor.requireAdmin();
        validatePage(page, size);
        var session = sessions.findById(sessionId).orElseThrow(() -> ApiException.notFound("안전귀가 세션"));

        var found = events.findByUserIdAndSessionId(session.getUserId(), sessionId, new EventPageRequest(page, size));
        var items = found.stream().limit(size).map(RiskEventDetailResponse::from).toList();
        return AdminRiskSessionDetailResponse.from(session,
                new RiskSessionHistoryPageResponse<>(items, found.size() > size));
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw ApiException.badRequest("페이지 번호 또는 크기가 허용 범위를 벗어났습니다.");
        }
    }

    // Fetch one extra event while keeping the requested page offset.
    private record EventPageRequest(int page, int size) implements Pageable {
        @Override public int getPageNumber() { return page; }
        @Override public int getPageSize() { return size + 1; }
        @Override public long getOffset() { return (long) page * size; }
        @Override public Sort getSort() { return Sort.unsorted(); }
        @Override public Pageable next() { return withPage(Math.incrementExact(page)); }
        @Override public Pageable previousOrFirst() { return hasPrevious() ? withPage(page - 1) : first(); }
        @Override public Pageable first() { return withPage(0); }
        @Override public boolean hasPrevious() { return page > 0; }

        @Override
        public Pageable withPage(int pageNumber) {
            validatePage(pageNumber, size);
            return new EventPageRequest(pageNumber, size);
        }
    }
}
