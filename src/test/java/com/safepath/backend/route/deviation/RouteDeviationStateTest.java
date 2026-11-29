package com.safepath.backend.route.deviation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
