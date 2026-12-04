package com.safepath.backend.route.deviation;

import com.safepath.backend.notification.NotificationService;
import com.safepath.backend.session.store.SelectedGuardianStore;
import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.route.dto.RouteRequest;
import com.safepath.backend.route.service.RouteService;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.session.dto.SelectedRoute;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.model.SafetyStatus;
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
    @Value("${safepath.route.repeat-question-seconds:30}")
    private long repeatQuestionSeconds = 30;
    private final RouteDeviationNotifier notifier;
    private final RouteStatusDelivery aiDelivery;
    private final RouteService routes;
    private final NotificationService notifications;
    private final SelectedGuardianStore guardians;
    private final RouteDeviationStore states = new RouteDeviationStore();

    public RouteDeviationService(RouteDistanceCalculator calculator, ActiveSessionStore sessions,
            @Value("${safepath.route.deviation-meters:50}") double deviationMeters,
            @Value("${safepath.route.return-meters:30}") double returnMeters,
            @Value("${safepath.route.consecutive-samples:3}") int requiredSamples,
            SimpMessagingTemplate messaging, RouteStatusDelivery aiDelivery, RouteService routes,
            NotificationService notifications, SelectedGuardianStore guardians) {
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
        this.routes = routes;
        this.notifications = notifications;
        this.guardians = guardians;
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
        state.updatePosition(new Coordinate(location.latitude(), location.longitude()));
        boolean shouldClearAi = state.isDeviated() && state.requiresAiSignal();
        state.observe(location.capturedAt(), distance, deviationMeters, returnMeters, requiredSamples)
                .ifPresent(questionId -> notifier.notifyOwner(channelId,
                        new DeviationNotice(session.id(), questionId, Instant.now(), distance)));
        if (repeatQuestionSeconds > 0) {
            state.repeatQuestion(Instant.now(), distance, deviationMeters, repeatQuestionSeconds)
                     .ifPresent(questionId -> {
                        if (state.questionCount() >= 3) {
                            synchronized (sessions) {
                                if (sessions.findById(session.id()).orElse(null) == session) {
                                    sessions.updateSafetyStatus(session.id(), session.userId(), SafetyStatus.EMERGENCY);
                                }
                            }
                        }
                        notifier.notifyOwner(channelId,
                                new DeviationNotice(session.id(), questionId, Instant.now(), distance));
                    });
        }
        if (shouldClearAi && !state.isDeviated()) {
            aiDelivery.update(session.id(), false, distance);
        }
    }

    public enum DeviationAnswer { YES, NO, TIMEOUT }

    public record DeviationNotice(UUID sessionId, UUID questionId, Instant detectedAt, double distanceMeters) { }

    public DeviationAnswer answer(UUID sessionId, Long ownerId, UUID questionId, DeviationAnswer answer) {
        if (sessionId == null || ownerId == null || questionId == null || answer == null) {
            throw ApiException.badRequest("질문과 응답은 필수입니다.");
        }
        ActiveSession session;
        RouteDeviationState state;
        SelectedRoute previousRoute;
        Coordinate position;
        java.util.Set<Long> selectedGuardians;
        synchronized (this) {
            synchronized (sessions) {
                session = sessions.findById(sessionId)
                        .filter(active -> active.userId().equals(ownerId))
                        .orElseThrow(() -> ApiException.notFound("활성 세션"));
                state = states.find(session.id());
                if (state == null) throw ApiException.conflict("응답할 수 있는 경로 이탈 질문이 아닙니다.");
                if (answer != DeviationAnswer.YES) {
                    boolean alreadyAnswered = state.hasAnswer();
                    DeviationAnswer accepted = state.answer(questionId, answer);
                    if (!alreadyAnswered && accepted == DeviationAnswer.TIMEOUT) {
                        sessions.updateSafetyStatus(sessionId, ownerId, SafetyStatus.EMERGENCY);
                    }
                    if (!alreadyAnswered && state.requiresAiSignal()) {
                        aiDelivery.update(sessionId, true, state.lastDistance());
                    }
                    return accepted;
                }
                if (!state.beginReroute(questionId)) return DeviationAnswer.YES;
                previousRoute = session.selectedRoute();
                position = state.lastPosition();
            }
        }
        try {
            if (previousRoute == null || previousRoute.coordinates() == null
                    || previousRoute.coordinates().isEmpty() || position == null) {
                throw ApiException.conflict("재탐색에 필요한 경로 또는 위치가 없습니다.");
            }
            var coordinates = previousRoute.coordinates();
            var destination = coordinates.get(coordinates.size() - 1);
            var result = routes.recommend(new RouteRequest(position, destination)).routes().stream()
                    .filter(route -> previousRoute.type().equals(route.type())).findFirst()
                    .orElseThrow(() -> ApiException.conflict("선택한 유형의 경로를 찾을 수 없습니다."));
            var replacement = new SelectedRoute(result.type(), result.coordinates(), result.distanceMeters(),
                    result.durationSeconds(), result.safetyScore(), previousRoute.destinationName());
            synchronized (this) {
                synchronized (sessions) {
                    if (sessions.findById(sessionId).orElse(null) != session
                            || session.selectedRoute() != previousRoute || !state.canCompleteReroute(questionId)) {
                        throw ApiException.conflict("재탐색 중 세션 또는 이탈 상태가 변경되었습니다.");
                    }
                    session.updateSelectedRoute(replacement);
                    if (state.requiresAiSignal()) {
                        aiDelivery.update(sessionId, false, state.lastDistance());
                    }
                    state.finishReroute(questionId);
                    selectedGuardians = guardians.findBySessionId(sessionId);
                }
            }
            try {
                notifications.sendRouteChangedNotification(ownerId, sessionId, selectedGuardians);
            } catch (RuntimeException failure) {
                log.warn("Route change notification failed for session {}", sessionId, failure);
            }
            return DeviationAnswer.YES;
        } catch (RuntimeException failure) {
            synchronized (this) {
                state.cancelReroute(questionId);
            }
            throw failure;
        }
    }

    @Scheduled(fixedDelayString = "${safepath.ai.route-status-poll-ms:5000}")
    public void removeEndedSessions() {
        synchronized (this) {
            states.removeIf(sessionId -> sessions.findById(sessionId).isEmpty());
        }
    }
}
