package com.safepath.backend.route.deviation;

import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.route.deviation.RouteDeviationService.DeviationAnswer;
import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The current deviation and question for one active session. */
final class RouteDeviationState {
    private boolean deviated;
    private int consecutive;
    private Instant lastLocation;
    private UUID questionId;
    private DeviationAnswer answer;
    private double lastDistance;
    private Coordinate lastPosition;
    private boolean rerouting;
    private UUID completedRerouteQuestionId;
    private Instant answeredAt;
    private boolean aiSignal;
    private int questionCount;

    boolean isDeviated() { return deviated; }
    boolean hasAnswer() { return answer != null; }
    int questionCount() { return questionCount; }
    boolean requiresAiSignal() { return aiSignal; }
    double lastDistance() { return lastDistance; }
    Coordinate lastPosition() { return lastPosition; }

    void updatePosition(Coordinate position) { lastPosition = position; }

    boolean accepts(Instant capturedAt) {
        return lastLocation == null || capturedAt.isAfter(lastLocation);
    }

    Optional<UUID> observe(Instant capturedAt, double distance, double deviationMeters,
            double returnMeters, int requiredSamples) {
        lastLocation = capturedAt;
        lastDistance = distance;
        boolean qualifies = deviated ? distance <= returnMeters : distance >= deviationMeters;
        consecutive = qualifies ? consecutive + 1 : 0;
        if (consecutive < requiredSamples) return Optional.empty();

        deviated = !deviated;
        consecutive = 0;
        answer = null;
        answeredAt = null;
        aiSignal = false;
        rerouting = false;
        if (deviated) completedRerouteQuestionId = null;
        questionId = deviated ? UUID.randomUUID() : null;
        questionCount = deviated ? 1 : 0;
        return Optional.ofNullable(questionId);
    }

    Optional<UUID> repeatQuestion(Instant now, double distance, double deviationMeters, long intervalSeconds) {
        if (!deviated || answer != DeviationAnswer.NO || rerouting || distance < deviationMeters
                || answeredAt == null || now.isBefore(answeredAt.plusSeconds(intervalSeconds))) return Optional.empty();
        questionId = UUID.randomUUID();
        questionCount++;
        answer = null;
        answeredAt = null;
        return Optional.of(questionId);
    }

    DeviationAnswer answer(UUID requestedQuestionId, DeviationAnswer requestedAnswer) {
        return answer(requestedQuestionId, requestedAnswer, Instant.now());
    }

    DeviationAnswer answer(UUID requestedQuestionId, DeviationAnswer requestedAnswer, Instant now) {
        if (!deviated || !requestedQuestionId.equals(questionId)) {
            throw ApiException.conflict("응답할 수 있는 경로 이탈 질문이 아닙니다.");
        }
        if (rerouting || (answer != null && answer != requestedAnswer)) {
            throw ApiException.conflict("이미 응답한 질문입니다.");
        }
        if (answer == null) {
            answeredAt = now;
            aiSignal = requestedAnswer == DeviationAnswer.NO || requestedAnswer == DeviationAnswer.TIMEOUT;
        }
        answer = requestedAnswer;
        return answer;
    }

    boolean beginReroute(UUID requestedQuestionId) {
        if (!deviated && requestedQuestionId.equals(completedRerouteQuestionId)) return false;
        if (!deviated || !requestedQuestionId.equals(questionId) || answer != null || rerouting) {
            throw ApiException.conflict("응답할 수 있는 경로 이탈 질문이 아닙니다.");
        }
        rerouting = true;
        return true;
    }

    boolean canCompleteReroute(UUID requestedQuestionId) {
        return deviated && rerouting && requestedQuestionId.equals(questionId);
    }

    void finishReroute(UUID requestedQuestionId) {
        if (!canCompleteReroute(requestedQuestionId)) {
            throw ApiException.conflict("응답할 수 있는 경로 이탈 질문이 아닙니다.");
        }
        deviated = false;
        consecutive = 0;
        rerouting = false;
        answer = null;
        answeredAt = null;
        aiSignal = false;
        questionId = null;
        completedRerouteQuestionId = requestedQuestionId;
        questionCount = 0;
    }

    void cancelReroute(UUID requestedQuestionId) {
        if (requestedQuestionId.equals(questionId)) rerouting = false;
    }
}
