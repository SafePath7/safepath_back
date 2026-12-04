package com.safepath.backend.route.deviation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.safepath.backend.route.deviation.RouteDeviationService.DeviationAnswer;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class RouteDeviationStateTest {
    @Test
    void requiresConsecutiveSamplesAtThresholdAndRejectsOldTimestamps() {
        var state = new RouteDeviationState();
        Instant at = Instant.parse("2026-11-28T12:00:00Z");
        assertTrue(state.accepts(at));
        assertTrue(state.observe(at, 50, 50, 30, 3).isEmpty());
        assertFalse(state.accepts(at));
        assertFalse(state.accepts(at.minusSeconds(1)));
        assertTrue(state.observe(at.plusSeconds(1), 49, 50, 30, 3).isEmpty());
        assertTrue(state.observe(at.plusSeconds(2), 50, 50, 30, 3).isEmpty());
        assertTrue(state.observe(at.plusSeconds(3), 50, 50, 30, 3).isEmpty());
        var questionId = state.observe(at.plusSeconds(4), 50, 50, 30, 3).orElseThrow();
        assertEquals(DeviationAnswer.YES, state.answer(questionId, DeviationAnswer.YES));
        assertTrue(state.observe(at.plusSeconds(5), 30, 50, 30, 3).isEmpty());
        assertTrue(state.observe(at.plusSeconds(6), 30, 50, 30, 3).isEmpty());
        assertTrue(state.observe(at.plusSeconds(7), 30, 50, 30, 3).isEmpty());
        assertTrue(state.observe(at.plusSeconds(8), 50, 50, 30, 3).isEmpty());
    }
    @Test
    void repeatsAnsweredNoOnlyAfterIntervalWhileStillOutsideAndKeepsAiSignal() {
        var state = new RouteDeviationState();
        Instant at = Instant.parse("2026-11-28T12:00:00Z");
        var first = state.observe(at, 50, 50, 30, 1).orElseThrow();
        state.answer(first, DeviationAnswer.NO, at);
        assertEquals(1, state.questionCount());
        assertTrue(state.repeatQuestion(at.plusSeconds(29), 50, 50, 30).isEmpty());
        assertTrue(state.repeatQuestion(at.plusSeconds(30), 49, 50, 30).isEmpty());
        var second = state.repeatQuestion(at.plusSeconds(30), 50, 50, 30).orElseThrow();
        assertNotEquals(first, second);
        assertEquals(2, state.questionCount());
        assertTrue(state.requiresAiSignal());
        assertTrue(state.repeatQuestion(at.plusSeconds(60), 50, 50, 30).isEmpty());
        state.answer(second, DeviationAnswer.NO, at.plusSeconds(31));
        var third = state.repeatQuestion(at.plusSeconds(61), 50, 50, 30).orElseThrow();
        assertEquals(3, state.questionCount());
        state.answer(third, DeviationAnswer.TIMEOUT, at.plusSeconds(62));
        assertTrue(state.repeatQuestion(at.plusSeconds(500), 50, 50, 30).isEmpty());
        state.observe(at.plusSeconds(501), 30, 50, 30, 1);
        assertFalse(state.requiresAiSignal());
        assertEquals(0, state.questionCount());
        assertTrue(state.repeatQuestion(at.plusSeconds(600), 50, 50, 30).isEmpty());
    }
}
