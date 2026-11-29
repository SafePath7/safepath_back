package com.safepath.backend.risk.service;

import java.util.Comparator;
import java.util.UUID;

import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.risk.entity.RiskEvent;
import com.safepath.backend.risk.entity.RiskEventMedia;
import com.safepath.backend.risk.entity.RiskSessionSnapshot;
import com.safepath.backend.risk.repository.RiskEventMediaRepository;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.repository.RiskSessionSnapshotRepository;

import com.safepath.backend.user.entity.User;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminRiskSessionDeletionService {
    private final RiskSessionSnapshotRepository sessions;
    private final RiskEventRepository events;
    private final RiskEventMediaRepository medias;
    private final RiskSessionBridge sessionBridge;
    private final EventMediaService mediaService;
    private final EntityManager entityManager;

    public AdminRiskSessionDeletionService(RiskSessionSnapshotRepository sessions, RiskEventRepository events,
            RiskEventMediaRepository medias, RiskSessionBridge sessionBridge, EventMediaService mediaService,
            EntityManager entityManager) {
        this.sessions = sessions;
        this.events = events;
        this.medias = medias;
        this.sessionBridge = sessionBridge;
        this.mediaService = mediaService;
        this.entityManager = entityManager;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteSession(Actor actor, UUID sessionId) {
        actor.requireAdmin();
        Long ownerId = entityManager.createQuery(
                "SELECT s.userId FROM RiskSessionSnapshot s WHERE s.id = :id", Long.class)
                .setParameter("id", sessionId)
                .getSingleResultOrNull();

        // Withdrawal takes the same user row lock before touching session data.
        if (ownerId == null || entityManager.find(User.class, ownerId, LockModeType.PESSIMISTIC_WRITE) == null) {
            throw ApiException.notFound("안전귀가 세션");
        }
        var session = sessions.findForUpdateById(sessionId)
                .filter(lockedSession -> ownerId.equals(lockedSession.getUserId()))
                .orElseThrow(() -> ApiException.notFound("안전귀가 세션"));
        if (!RiskSessionSnapshot.ENDED.equals(session.getStatus())
                || sessionBridge.findActiveSession(sessionId).isPresent()) {
            throw ApiException.conflict("종료된 안전귀가 세션만 삭제할 수 있습니다.");
        }

        var lockedEvents = events.findByUserIdAndSessionId(ownerId, sessionId, Pageable.unpaged())
                .stream()
                .map(RiskEvent::getId)
                .sorted()
                .map(id -> events.findForUpdateById(id)
                        .orElseThrow(() -> ApiException.notFound("위험 이벤트")))
                .toList();

        var sessionMedia = lockedEvents.stream()
                .flatMap(event -> medias.findByEventIdOrderById(event.getId()).stream())
                .sorted(Comparator.comparing(RiskEventMedia::getId))
                .toList();
        for (var media : sessionMedia) {
            long eventId = media.getEventId();
            long mediaId = media.getId();
            // The locking lookup must load the URL again if retention cleared it.
            entityManager.detach(media);
            mediaService.deleteEventMedia(actor, eventId, mediaId);
        }

        events.deleteAll(lockedEvents);
        events.flush();
        sessions.delete(session);
        sessions.flush();
    }
}
