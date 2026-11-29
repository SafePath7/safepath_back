package com.safepath.backend.route.deviation;

import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.messaging.simp.SimpMessagingTemplate;

@Service
public class RouteDeviationService {
    private static final Logger log = LoggerFactory.getLogger(RouteDeviationService.class);
    private final RouteDistanceCalculator calculator;
    private final ActiveSessionStore sessions;
    private final double deviationMeters;
    private final double returnMeters;
    private final int requiredSamples;
    private final RouteDeviationNotifier notifier;
    private final RouteStatusDelivery aiDelivery;
    private final RouteDeviationStore states = new RouteDeviationStore();

    public RouteDeviationService(RouteDistanceCalculator calculator, ActiveSessionStore sessions,
            @Value("${safepath.route.deviation-meters:50}") double deviationMeters,
            @Value("${safepath.route.return-meters:30}") double returnMeters,
            @Value("${safepath.route.consecutive-samples:3}") int requiredSamples,
            SimpMessagingTemplate messaging, RouteStatusDelivery aiDelivery) {
        if (!Double.isFinite(deviationMeters) || !Double.isFinite(returnMeters)
                || returnMeters < 0 || deviationMeters <= returnMeters || requiredSamples < 1) {
            throw new IllegalArgumentException("Invalid route deviation settings");
        }
        this.calculator = calculator;
        this.sessions = sessions;
        this.deviationMeters = deviationMeters;
        this.returnMeters = returnMeters;
        this.requiredSamples = requiredSamples;
        this.notifier = new RouteDeviationNotifier(messaging);
        this.aiDelivery = aiDelivery;
    }

    public synchronized void observe(ActiveSession session, LocationUpdateRequest location, String channelId) {
        if (session.selectedRoute() == null || location.capturedAt() == null) return;
        RouteDeviationState state = states.getOrCreate(session.id());
        if (!state.accepts(location.capturedAt())) return;
        double distance;
        try {
            distance = calculator.distanceMeters(new Coordinate(location.latitude(), location.longitude()),
                    session.selectedRoute().coordinates());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            log.warn("Cannot evaluate route for session {}", session.id());
            return;
        }
        boolean shouldClearAi = state.isDeviated() && state.requiresAiSignal();
        state.observe(location.capturedAt(), distance, deviationMeters, returnMeters, requiredSamples)
                .ifPresent(questionId -> notifier.notifyOwner(channelId,
                        new DeviationNotice(session.id(), questionId, Instant.now(), distance)));
        if (shouldClearAi && !state.isDeviated()) {
            aiDelivery.update(session.id(), false, distance);
        }
    }

    public enum DeviationAnswer { YES, NO, TIMEOUT }

    public record DeviationNotice(UUID sessionId, UUID questionId, Instant detectedAt, double distanceMeters) { }

    public synchronized DeviationAnswer answer(UUID sessionId, Long ownerId, UUID questionId, DeviationAnswer answer) {
        if (sessionId == null || ownerId == null || questionId == null || answer == null) {
            throw ApiException.badRequest("질문과 응답은 필수입니다.");
        }
        synchronized (sessions) {
            ActiveSession session = sessions.findById(sessionId)
                    .filter(active -> active.userId().equals(ownerId))
                    .orElseThrow(() -> ApiException.notFound("활성 세션"));
            RouteDeviationState state = states.find(session.id());
            if (state == null) {
                throw ApiException.conflict("응답할 수 있는 경로 이탈 질문이 아닙니다.");
            }
            boolean alreadyAnswered = state.hasAnswer();
            DeviationAnswer accepted = state.answer(questionId, answer);
            if (!alreadyAnswered && state.requiresAiSignal()) {
                aiDelivery.update(sessionId, true, state.lastDistance());
            }
            return accepted;
        }
    }

    @Scheduled(fixedDelayString = "${safepath.ai.route-status-poll-ms:5000}")
    public void removeEndedSessions() {
        synchronized (this) {
            states.removeIf(sessionId -> sessions.findById(sessionId).isEmpty());
        }
    }
}
