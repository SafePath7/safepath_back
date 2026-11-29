package com.safepath.backend.route.deviation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.session.dto.SelectedRoute;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.route.deviation.RouteDeviationService.DeviationAnswer;
import com.safepath.backend.route.deviation.RouteDeviationService.DeviationNotice;

class RouteDeviationServiceTest {
    @Test
    void intentionalDeviationDoesNotSendAiSignalOnAnswerOrReturn() {
        var messaging = mock(SimpMessagingTemplate.class);
        var store = new ActiveSessionStore();
        var delivery = mock(RouteStatusDelivery.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), store, 50, 30, 3, messaging, delivery);
        var route = new SelectedRoute("FASTEST", List.of(new Coordinate(0.0, 0.0),
                new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
        store.saveSession(session);
        Instant start = Instant.parse("2026-11-28T12:00:00Z");
        for (int i = 0; i < 3; i++) observe(service, session, 0.001, start.plusSeconds(i));
        var notice = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSend(eq("/topic/connections/channel/route-deviation"), notice.capture());
        var questionId = ((DeviationNotice) notice.getValue()).questionId();
        service.answer(session.id(), 1L, questionId, DeviationAnswer.YES);
        for (int i = 3; i < 6; i++) observe(service, session, 0.0, start.plusSeconds(i));
        verify(delivery, never()).update(eq(session.id()), org.mockito.ArgumentMatchers.anyBoolean(),
                org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    void validatesQuestionOwnershipAndRejectsLateOrConflictingAnswers() {
        var messaging = mock(SimpMessagingTemplate.class);
        var store = new ActiveSessionStore();
        var delivery = mock(RouteStatusDelivery.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), store, 50, 30, 3, messaging, delivery);
        var route = new SelectedRoute("FASTEST", List.of(new Coordinate(0.0, 0.0),
                new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
        store.saveSession(session);
        Instant start = Instant.parse("2026-11-28T12:00:00Z");
        for (int i = 0; i < 3; i++) observe(service, session, 0.001, start.plusSeconds(i));
        var notice = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSend(eq("/topic/connections/channel/route-deviation"), notice.capture());
        var first = (DeviationNotice) notice.getValue();
        assertNotNull(first.questionId());
        assertEquals(session.id(), first.sessionId());
        assertEquals(404, assertThrows(ApiException.class, () -> service.answer(session.id(), 2L,
                first.questionId(), DeviationAnswer.YES)).status().value());
        assertEquals(DeviationAnswer.NO, service.answer(session.id(), 1L, first.questionId(), DeviationAnswer.NO));
        assertEquals(DeviationAnswer.NO, service.answer(session.id(), 1L, first.questionId(), DeviationAnswer.NO));
        verify(delivery, times(1)).update(eq(session.id()), eq(true), org.mockito.ArgumentMatchers.anyDouble());
        assertEquals(409, assertThrows(ApiException.class, () -> service.answer(session.id(), 1L,
                first.questionId(), DeviationAnswer.YES)).status().value());
        for (int i = 3; i < 6; i++) observe(service, session, 0.0, start.plusSeconds(i));
        verify(delivery).update(eq(session.id()), eq(false), org.mockito.ArgumentMatchers.anyDouble());
        for (int i = 6; i < 9; i++) observe(service, session, 0.001, start.plusSeconds(i));
        var notices = ArgumentCaptor.forClass(Object.class);
        verify(messaging, times(2)).convertAndSend(eq("/topic/connections/channel/route-deviation"), notices.capture());
        var second = (DeviationNotice) notices.getAllValues().get(1);
        assertNotEquals(first.questionId(), second.questionId());
        assertEquals(409, assertThrows(ApiException.class, () -> service.answer(session.id(), 1L,
                first.questionId(), DeviationAnswer.NO)).status().value());
        assertEquals(DeviationAnswer.TIMEOUT, service.answer(session.id(), 1L, second.questionId(), DeviationAnswer.TIMEOUT));
        verify(delivery, times(2)).update(eq(session.id()), eq(true), org.mockito.ArgumentMatchers.anyDouble());
        store.remove(session.id());
        assertEquals(404, assertThrows(ApiException.class, () -> service.answer(session.id(), 1L,
                second.questionId(), DeviationAnswer.TIMEOUT)).status().value());
    }
    @Test
    void notifiesOwnerOnceAfterThreeSamplesAndAgainAfterReturnAndNewDeviation() {
        var messaging = mock(SimpMessagingTemplate.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), mock(ActiveSessionStore.class),
                50, 30, 3, messaging, mock(RouteStatusDelivery.class));
        var route = new SelectedRoute("FASTEST", List.of(new Coordinate(0.0, 0.0),
                new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
        Instant start = Instant.parse("2026-11-28T12:00:00Z");
        for (int i = 0; i < 2; i++) observe(service, session, 0.001, start.plusSeconds(i));
        verify(messaging, never()).convertAndSend(eq("/topic/connections/channel/route-deviation"), any(Object.class));
        for (int i = 2; i < 5; i++) observe(service, session, 0.001, start.plusSeconds(i));
        verify(messaging, times(1)).convertAndSend(eq("/topic/connections/channel/route-deviation"), any(Object.class));
        for (int i = 5; i < 8; i++) observe(service, session, 0.0, start.plusSeconds(i));
        for (int i = 8; i < 10; i++) observe(service, session, 0.001, start.plusSeconds(i));
        verify(messaging, times(1)).convertAndSend(eq("/topic/connections/channel/route-deviation"), any(Object.class));
        observe(service, session, 0.001, start.plusSeconds(10));
        verify(messaging, times(2)).convertAndSend(eq("/topic/connections/channel/route-deviation"), any(Object.class));
    }

    private void observe(RouteDeviationService service, ActiveSession session, double latitude, Instant at) {
        service.observe(session, new LocationUpdateRequest(latitude, 0.005, 5.0, at), "channel");
    }
}
