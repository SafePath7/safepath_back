package com.safepath.backend.route.deviation;

import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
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
    private final SimpMessagingTemplate messaging;
    private final Map<UUID, State> states = new HashMap<>();

    private static class State {
        boolean deviated;
        int consecutive;
        Instant lastLocation;
        Instant changedAt;
        UUID questionId;
        DeviationAnswer answer;
    }

    public RouteDeviationService(RouteDistanceCalculator calculator, ActiveSessionStore sessions,
            @Value("${safepath.route.deviation-meters:50}") double deviationMeters,
            @Value("${safepath.route.return-meters:30}") double returnMeters,
            @Value("${safepath.route.consecutive-samples:3}") int requiredSamples,
            SimpMessagingTemplate messaging) {
        if (!Double.isFinite(deviationMeters) || !Double.isFinite(returnMeters)
                || returnMeters < 0 || deviationMeters <= returnMeters || requiredSamples < 1) {
            throw new IllegalArgumentException("Invalid route deviation settings");
        }
        this.calculator = calculator;
        this.sessions = sessions;
        this.deviationMeters = deviationMeters;
        this.returnMeters = returnMeters;
        this.requiredSamples = requiredSamples;
        this.messaging = messaging;
    }

    public synchronized void observe(ActiveSession session, LocationUpdateRequest location, String channelId) {
        if (session.selectedRoute() == null || location.capturedAt() == null) return;
        State state = states.computeIfAbsent(session.id(), ignored -> new State());
        if (state.lastLocation != null && !location.capturedAt().isAfter(state.lastLocation)) return;
        double distance;
        try {
            distance = calculator.distanceMeters(new Coordinate(location.latitude(), location.longitude()),
                    session.selectedRoute().coordinates());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            log.warn("Cannot evaluate route for session {}", session.id());
            return;
        }
        state.lastLocation = location.capturedAt();
        boolean qualifies = state.deviated ? distance <= returnMeters : distance >= deviationMeters;
        state.consecutive = qualifies ? state.consecutive + 1 : 0;
        if (state.consecutive >= requiredSamples) {
            state.deviated = !state.deviated;
            state.consecutive = 0;
            state.changedAt = Instant.now();
            if (state.deviated) {
                state.questionId = UUID.randomUUID();
                state.answer = null;
                try {
                    messaging.convertAndSend("/topic/connections/" + channelId + "/route-deviation",
                            new DeviationNotice(session.id(), state.questionId, state.changedAt, distance));
                } catch (RuntimeException failure) {
                    log.warn("Route deviation notification failed for session {}", session.id(), failure);
                }
            } else {
                state.questionId = null;
                state.answer = null;
            }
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
            State state = states.get(session.id());
            if (state == null || !state.deviated || !questionId.equals(state.questionId)) {
                throw ApiException.conflict("응답할 수 있는 경로 이탈 질문이 아닙니다.");
            }
            if (state.answer != null && state.answer != answer) {
                throw ApiException.conflict("이미 응답한 질문입니다.");
            }
            state.answer = answer;
            return answer;
        }
    }

    @Scheduled(fixedDelayString = "${safepath.ai.route-status-poll-ms:5000}")
    public void removeEndedSessions() {
        synchronized (this) {
            states.entrySet().removeIf(entry -> sessions.findById(entry.getKey()).isEmpty());
        }
    }
}
