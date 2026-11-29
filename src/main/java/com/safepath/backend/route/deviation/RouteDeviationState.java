package com.safepath.backend.route.deviation;

import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.route.deviation.RouteDeviationService.DeviationAnswer;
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

    boolean isDeviated() { return deviated; }
    boolean hasAnswer() { return answer != null; }
    boolean requiresAiSignal() { return answer == DeviationAnswer.NO || answer == DeviationAnswer.TIMEOUT; }
    double lastDistance() { return lastDistance; }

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
        questionId = deviated ? UUID.randomUUID() : null;
        return Optional.ofNullable(questionId);
    }

    DeviationAnswer answer(UUID requestedQuestionId, DeviationAnswer requestedAnswer) {
        if (!deviated || !requestedQuestionId.equals(questionId)) {
            throw ApiException.conflict("응답할 수 있는 경로 이탈 질문이 아닙니다.");
        }
        if (answer != null && answer != requestedAnswer) {
            throw ApiException.conflict("이미 응답한 질문입니다.");
        }
        answer = requestedAnswer;
        return answer;
    }
}
