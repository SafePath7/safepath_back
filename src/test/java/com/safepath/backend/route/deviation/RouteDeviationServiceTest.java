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
import com.safepath.backend.session.model.SafetyStatus;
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
import com.safepath.backend.route.service.RouteService;
import com.safepath.backend.route.dto.RouteResponse;
import com.safepath.backend.route.dto.RouteRequest;

class RouteDeviationServiceTest {
    private final com.safepath.backend.notification.NotificationService notifications = mock(com.safepath.backend.notification.NotificationService.class);
    private final com.safepath.backend.session.store.SelectedGuardianStore guardians = mock(com.safepath.backend.session.store.SelectedGuardianStore.class);
    @Test
    void intentionalDeviationDoesNotSendAiSignalOnAnswerOrReturn() {
        var messaging = mock(SimpMessagingTemplate.class);
        var store = new ActiveSessionStore();
        var delivery = mock(RouteStatusDelivery.class);
        var routeService = mock(RouteService.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), store, 50, 30, 3, messaging, delivery, routeService, notifications, guardians);
        var route = new SelectedRoute("FASTEST", List.of(new Coordinate(0.0, 0.0),
                new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
        store.saveSession(session);
        Instant start = Instant.parse("2026-11-28T12:00:00Z");
        for (int i = 0; i < 3; i++) observe(service, session, 0.001, start.plusSeconds(i));
        var notice = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSend(eq("/topic/connections/channel/route-deviation"), notice.capture());
        var questionId = ((DeviationNotice) notice.getValue()).questionId();
        var replacement = new RouteResponse.Route("FASTEST", List.of(new Coordinate(0.001, 0.005),
                new Coordinate(0.0, 0.01)), 800.0, 500.0, null, 1.0, java.util.Map.of(), List.of());
        when(routeService.recommend(any(RouteRequest.class))).thenReturn(new RouteResponse(1, List.of(replacement)));
        when(guardians.findBySessionId(session.id())).thenReturn(java.util.Set.of(2L));
        service.answer(session.id(), 1L, questionId, DeviationAnswer.YES);
        assertEquals(replacement.coordinates(), session.selectedRoute().coordinates());
        assertEquals("FASTEST", session.selectedRoute().type());
        service.answer(session.id(), 1L, questionId, DeviationAnswer.YES);
        verify(notifications, times(1)).sendRouteChangedNotification(1L, session.id(), java.util.Set.of(2L));
        var routeRequest = ArgumentCaptor.forClass(RouteRequest.class);
        verify(routeService, times(1)).recommend(routeRequest.capture());
        assertEquals(new Coordinate(0.001, 0.005), routeRequest.getValue().origin());
        assertEquals(new Coordinate(0.0, 0.01), routeRequest.getValue().destination());
        for (int i = 3; i < 6; i++) observe(service, session, 0.0, start.plusSeconds(i));
        verify(delivery, never()).update(eq(session.id()), org.mockito.ArgumentMatchers.anyBoolean(),
                org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    void rerouteFailurePreservesOriginalRouteAndAllowsRetry() {
        var messaging = mock(SimpMessagingTemplate.class);
        var store = new ActiveSessionStore();
        var routeService = mock(RouteService.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), store, 50, 30, 3,
                messaging, mock(RouteStatusDelivery.class), routeService, notifications, guardians);
        var route = new SelectedRoute("SAFEST", List.of(new Coordinate(0.0, 0.0),
                new Coordinate(0.0, 0.01)), 1000.0, 600.0, 80.0, "Home");
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
        store.saveSession(session);
        Instant start = Instant.parse("2026-11-28T12:00:00Z");
        for (int i = 0; i < 3; i++) observe(service, session, 0.001, start.plusSeconds(i));
        var notice = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSend(eq("/topic/connections/channel/route-deviation"), notice.capture());
        UUID questionId = ((DeviationNotice) notice.getValue()).questionId();
        var fastest = new RouteResponse.Route("FASTEST", List.of(new Coordinate(0.001, 0.005),
                new Coordinate(0.0, 0.01)), 100.0, 50.0, 20.0, 1.0, java.util.Map.of(), List.of());
        var safest = new RouteResponse.Route("SAFEST", List.of(new Coordinate(0.001, 0.005),
                new Coordinate(0.0, 0.01)), 800.0, 500.0, 95.0, 1.0, java.util.Map.of(), List.of());
        when(routeService.recommend(any(RouteRequest.class)))
                .thenThrow(ApiException.badRequest("routing unavailable"))
                .thenReturn(new RouteResponse(2, List.of(fastest, safest)));
        assertThrows(ApiException.class, () -> service.answer(session.id(), 1L, questionId, DeviationAnswer.YES));
        assertEquals(route, session.selectedRoute());
        assertEquals(DeviationAnswer.YES, service.answer(session.id(), 1L, questionId, DeviationAnswer.YES));
        assertEquals("SAFEST", session.selectedRoute().type());
        assertEquals(800.0, session.selectedRoute().distanceMeters());
        assertEquals("Home", session.selectedRoute().destinationName());
    }

    @Test
    void doesNotApplyRerouteAfterSessionEnds() {
        var messaging = mock(SimpMessagingTemplate.class);
        var store = new ActiveSessionStore();
        var routeService = mock(RouteService.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), store, 50, 30, 3,
                messaging, mock(RouteStatusDelivery.class), routeService, notifications, guardians);
        var route = new SelectedRoute("RECOMMENDED", List.of(new Coordinate(0.0, 0.0),
                new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
        store.saveSession(session);
        Instant start = Instant.parse("2026-11-28T12:00:00Z");
        for (int i = 0; i < 3; i++) observe(service, session, 0.001, start.plusSeconds(i));
        var notice = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSend(eq("/topic/connections/channel/route-deviation"), notice.capture());
        UUID questionId = ((DeviationNotice) notice.getValue()).questionId();
        var candidate = new RouteResponse.Route("RECOMMENDED", route.coordinates(), 900.0,
                500.0, null, 1.0, java.util.Map.of(), List.of());
        when(routeService.recommend(any(RouteRequest.class))).thenAnswer(invocation -> {
            store.remove(session.id());
            return new RouteResponse(1, List.of(candidate));
        });
        assertEquals(409, assertThrows(ApiException.class,
                () -> service.answer(session.id(), 1L, questionId, DeviationAnswer.YES)).status().value());
        assertEquals(route, session.selectedRoute());
    }

    @Test
    void validatesQuestionOwnershipAndRejectsLateOrConflictingAnswers() {
        var messaging = mock(SimpMessagingTemplate.class);
        var store = new ActiveSessionStore();
        var delivery = mock(RouteStatusDelivery.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), store, 50, 30, 3, messaging, delivery, mock(RouteService.class), notifications, guardians);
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
        assertEquals(SafetyStatus.SAFE, session.safetyStatus());
        assertEquals(DeviationAnswer.TIMEOUT, service.answer(session.id(), 1L, second.questionId(), DeviationAnswer.TIMEOUT));
        assertEquals(SafetyStatus.EMERGENCY, session.safetyStatus());
        assertEquals(DeviationAnswer.TIMEOUT, service.answer(session.id(), 1L, second.questionId(), DeviationAnswer.TIMEOUT));
        assertEquals(SafetyStatus.EMERGENCY, session.safetyStatus());
        verify(delivery, times(2)).update(eq(session.id()), eq(true), org.mockito.ArgumentMatchers.anyDouble());
        store.remove(session.id());
        assertEquals(404, assertThrows(ApiException.class, () -> service.answer(session.id(), 1L,
                second.questionId(), DeviationAnswer.TIMEOUT)).status().value());
    }
    @Test
    void notifiesOwnerOnceAfterThreeSamplesAndAgainAfterReturnAndNewDeviation() {
        var messaging = mock(SimpMessagingTemplate.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), mock(ActiveSessionStore.class),
                50, 30, 3, messaging, mock(RouteStatusDelivery.class), mock(RouteService.class), notifications, guardians);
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

    @Test
    void thirdQuestionMarksSessionEmergencyAndReturnResetsCount() {
        var messaging = mock(SimpMessagingTemplate.class);
        var store = new ActiveSessionStore();
        var service = new RouteDeviationService(new RouteDistanceCalculator(), store, 50, 30, 3,
                messaging, mock(RouteStatusDelivery.class), mock(RouteService.class), notifications, guardians);
        var route = new SelectedRoute("FASTEST", List.of(new Coordinate(0.0, 0.0),
                new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
        var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
        store.saveSession(session);
        Instant at = Instant.parse("2026-11-28T12:00:00Z");
        for (int i = 0; i < 3; i++) observe(service, session, 0.001, at.plusSeconds(i));
        var notices = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSend(eq("/topic/connections/channel/route-deviation"), notices.capture());
        var first = (DeviationNotice) notices.getValue();
        service.answer(session.id(), 1L, first.questionId(), DeviationAnswer.NO);
        var states = (RouteDeviationStore) org.springframework.test.util.ReflectionTestUtils.getField(service, "states");
        var state = states.find(session.id());
        org.springframework.test.util.ReflectionTestUtils.setField(state, "answeredAt", Instant.now().minusSeconds(31));
        observe(service, session, 0.001, at.plusSeconds(3));
        assertEquals(SafetyStatus.SAFE, session.safetyStatus());
        verify(messaging, times(2)).convertAndSend(eq("/topic/connections/channel/route-deviation"), notices.capture());
        var second = (DeviationNotice) notices.getValue();
        service.answer(session.id(), 1L, second.questionId(), DeviationAnswer.NO);
        org.springframework.test.util.ReflectionTestUtils.setField(state, "answeredAt", Instant.now().minusSeconds(31));
        observe(service, session, 0.001, at.plusSeconds(4));
        assertEquals(SafetyStatus.EMERGENCY, session.safetyStatus());
        verify(messaging, times(3)).convertAndSend(eq("/topic/connections/channel/route-deviation"), any(Object.class));
        for (int i = 5; i < 8; i++) observe(service, session, 0.0, at.plusSeconds(i));
        assertEquals(0, state.questionCount());
    }

    private void observe(RouteDeviationService service, ActiveSession session, double latitude, Instant at) {
        service.observe(session, new LocationUpdateRequest(latitude, 0.005, 5.0, at), "channel");
    }
}
