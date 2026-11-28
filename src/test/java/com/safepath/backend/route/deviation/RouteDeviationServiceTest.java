package com.safepath.backend.route.deviation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.session.dto.SelectedRoute;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RouteDeviationServiceTest {
    @Test
    void sendsOnlyAfterThreeConsecutiveSamplesAndAgainOnReturn() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> received = new ArrayList<>();
        server.createContext("/status", exchange -> {
            received.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var store = mock(ActiveSessionStore.class);
            var route = new SelectedRoute("FASTEST", List.of(new Coordinate(0.0, 0.0),
                    new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
            var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
            when(store.findById(session.id())).thenReturn(Optional.of(session));
            var service = new RouteDeviationService(new RouteDistanceCalculator(), store,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/status", 50, 30, 3);
            Instant start = Instant.parse("2026-11-28T12:00:00Z");
            for (int i = 0; i < 2; i++) service.observe(session, location(0.001, start.plusSeconds(i)));
            service.sendUpdates();
            assertTrue(received.isEmpty());
            service.observe(session, location(0.001, start.plusSeconds(2)));
            service.sendUpdates();
            service.sendUpdates();
            assertEquals(1, received.size());
            assertTrue(received.get(0).contains("\"deviated\":true"));
            for (int i = 3; i < 6; i++) service.observe(session, location(0.0, start.plusSeconds(i)));
            service.sendUpdates();
            assertEquals(2, received.size());
            assertTrue(received.get(1).contains("\"deviated\":false"));
        } finally {
            server.stop(0);
        }
    }

    private LocationUpdateRequest location(double latitude, Instant at) {
        return new LocationUpdateRequest(latitude, 0.005, 5.0, at);
    }
}
