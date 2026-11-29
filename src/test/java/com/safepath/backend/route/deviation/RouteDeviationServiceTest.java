package com.safepath.backend.route.deviation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.session.dto.SelectedRoute;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class RouteDeviationServiceTest {
    @Test
    void notifiesOwnerOnceAfterThreeSamplesAndAgainAfterReturnAndNewDeviation() {
        var messaging = mock(SimpMessagingTemplate.class);
        var service = new RouteDeviationService(new RouteDistanceCalculator(), mock(ActiveSessionStore.class),
                50, 30, 3, messaging);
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
