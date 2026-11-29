package com.safepath.backend.route.deviation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RouteStatusDeliveryTest {
    @Test
    void retriesFailedDeliveryAndSendsReturnWithoutRepeatedUpdates() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> requests = new ArrayList<>();
        server.createContext("/api/ai/route-status", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(requests.size() == 1 ? 500 : 200, -1);
            exchange.close();
        });
        server.start();
        try {
            var store = new ActiveSessionStore();
            var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now());
            store.saveSession(session);
            var delivery = new RouteStatusDelivery("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/api/ai/route-status", store);
            delivery.update(session.id(), true, 85.2);
            delivery.deliverPending();
            delivery.deliverPending();
            delivery.deliverPending();
            assertEquals(2, requests.size());
            assertEquals(requests.get(0), requests.get(1));
            assertTrue(requests.get(0).contains("\"sessionId\":\"" + session.id() + "\""));
            assertTrue(requests.get(0).contains("\"deviated\":true"));
            assertTrue(requests.get(0).contains("\"distanceM\":85.2"));
            delivery.update(session.id(), false, 20.0);
            delivery.deliverPending();
            delivery.deliverPending();
            assertEquals(3, requests.size());
            assertTrue(requests.get(2).contains("\"deviated\":false"));
            assertTrue(requests.get(2).contains("\"distanceM\":20.0"));
        } finally {
            server.stop(0);
        }
    }
}
