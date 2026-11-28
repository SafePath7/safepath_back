package com.safepath.backend.route.deviation;

import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class RouteDeviationService {
    private static final Logger log = LoggerFactory.getLogger(RouteDeviationService.class);
    private final RouteDistanceCalculator calculator;
    private final ActiveSessionStore sessions;
    private final URI endpoint;
    private final double deviationMeters;
    private final double returnMeters;
    private final int requiredSamples;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Map<UUID, State> states = new HashMap<>();

    private static class State {
        boolean deviated;
        int consecutive;
        double distance;
        Instant lastLocation;
        Instant changedAt;
        Instant lastSent;
        boolean pending;
    }

    public RouteDeviationService(RouteDistanceCalculator calculator, ActiveSessionStore sessions,
            @Value("${safepath.ai.route-status-url:http://ai:8000/api/ai/route-status}") String url,
            @Value("${safepath.route.deviation-meters:50}") double deviationMeters,
            @Value("${safepath.route.return-meters:30}") double returnMeters,
            @Value("${safepath.route.consecutive-samples:3}") int requiredSamples) {
        if (!Double.isFinite(deviationMeters) || !Double.isFinite(returnMeters)
                || returnMeters < 0 || deviationMeters <= returnMeters || requiredSamples < 1) {
            throw new IllegalArgumentException("Invalid route deviation settings");
        }
        this.calculator = calculator;
        this.sessions = sessions;
        this.endpoint = URI.create(url);
        this.deviationMeters = deviationMeters;
        this.returnMeters = returnMeters;
        this.requiredSamples = requiredSamples;
    }

    public synchronized void observe(ActiveSession session, LocationUpdateRequest location) {
        if (session.selectedRoute() == null || location.capturedAt() == null) return;
        State state = states.computeIfAbsent(session.id(), ignored -> new State());
        if (state.lastLocation != null && !location.capturedAt().isAfter(state.lastLocation)) return;
        double distance;
        try {
            distance = calculator.distanceMeters(new Coordinate(location.latitude(), location.longitude()),
                    session.selectedRoute().coordinates());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            log.warn("Cannot evaluate route for session {}", session.id());
            return;
        }
        state.lastLocation = location.capturedAt();
        state.distance = distance;
        boolean qualifies = state.deviated ? distance <= returnMeters : distance >= deviationMeters;
        state.consecutive = qualifies ? state.consecutive + 1 : 0;
        if (state.consecutive >= requiredSamples) {
            state.deviated = !state.deviated;
            state.consecutive = 0;
            state.changedAt = Instant.now();
            state.pending = true;
        }
    }

    @Scheduled(fixedDelayString = "${safepath.ai.route-status-poll-ms:5000}")
    public void sendUpdates() {
        Map<UUID, Signal> outgoing = new HashMap<>();
        synchronized (this) {
            Instant now = Instant.now();
            states.entrySet().removeIf(entry -> sessions.findById(entry.getKey()).isEmpty());
            states.forEach ( (id, state) -> {
                if (state.pending || (state.deviated && (state.lastSent == null
                        || !state.lastSent.plus(Duration.ofMinutes(3)).isAfter(now)))) {
                    outgoing.put(id, new Signal(state.deviated, state.distance, now, state.changedAt));
                }
            });
        }
        outgoing.forEach(this::send);
    }

    private record Signal(boolean deviated, double distance, Instant at, Instant changedAt) { }

    private void send(UUID id, Signal signal) {
        String json = "{\"sessionId\":\"" + id + "\",\"deviated\":" + signal.deviated()
                + ",\"at\":\"" + signal.at() + "\",\"distanceM\":" + signal.distance() + "}";
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        try {
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status < 200 || status >= 300) throw new IllegalStateException("AI returned HTTP " + status);
            synchronized (this) {
                State state = states.get(id);
                if (state != null && java.util.Objects.equals(state.changedAt, signal.changedAt())) {
                    state.pending = false;
                    state.lastSent = Instant.now();
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.warn("Route status delivery interrupted for session {}", id);
        } catch (Exception failure) {
            log.warn("Route status delivery failed for session {}: {}", id, failure.toString());
        }
    }
}
