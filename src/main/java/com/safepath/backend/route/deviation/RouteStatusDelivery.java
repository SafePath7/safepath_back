package com.safepath.backend.route.deviation;

import com.safepath.backend.session.store.ActiveSessionStore;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Delivers the most recent route state without blocking location or response requests. */
@Component
public class RouteStatusDelivery {
    private static final Logger log = LoggerFactory.getLogger(RouteStatusDelivery.class);
    private static final Duration REFRESH_INTERVAL = Duration.ofMinutes(3);
    private final URI endpoint;
    private final ActiveSessionStore sessions;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Map<UUID, Pending> pending = new HashMap<>();

    private static final class Pending {
        Signal signal;
        boolean dirty = true;
        Instant lastSent;

        Pending(Signal signal) { this.signal = signal; }
    }

    private record Signal(UUID sessionId, boolean deviated, Instant at, double distanceM) { }

    public RouteStatusDelivery(@Value("${safepath.ai.route-status-url:http://ai:8000/api/ai/route-status}") String url,
            ActiveSessionStore sessions) {
        this.endpoint = URI.create(url);
        this.sessions = sessions;
    }

    synchronized void update(UUID sessionId, boolean deviated, double distanceMeters) {
        Pending previous = pending.get(sessionId);
        Instant at = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (previous != null && !at.isAfter(previous.signal.at())) {
            at = previous.signal.at().plusMillis(1);
        }
        pending.put(sessionId, new Pending(new Signal(sessionId, deviated, at, distanceMeters)));
    }

    @Scheduled(fixedDelayString = "${safepath.ai.route-status-poll-ms:5000}")
    public void deliverPending() {
        Map<UUID, Signal> outgoing = new HashMap<>();
        synchronized (this) {
            Instant now = Instant.now();
            pending.forEach((id, entry) -> {
                if (entry.dirty || (entry.signal.deviated() && entry.lastSent != null
                        && !entry.lastSent.plus(REFRESH_INTERVAL).isAfter(now))) {
                    outgoing.put(id, entry.signal);
                }
            });
        }
        outgoing.forEach((id, signal) -> {
            if (sessions.findById(id).isEmpty()) {
                synchronized (this) {
                    Pending current = pending.get(id);
                    if (current != null && current.signal == signal) pending.remove(id);
                }
            } else {
                send(signal);
            }
        });
    }

    private void send(Signal signal) {
        String json = "{\"sessionId\":\"" + signal.sessionId() + "\",\"deviated\":" + signal.deviated()
                + ",\"at\":\"" + signal.at() + "\",\"distanceM\":" + signal.distanceM() + "}";
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        try {
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status < 200 || status >= 300) {
                log.warn("AI route status request failed: status={}", status);
                return;
            }
            synchronized (this) {
                Pending current = pending.get(signal.sessionId());
                if (current != null && current.signal == signal) {
                    if (signal.deviated()) {
                        current.dirty = false;
                        current.lastSent = Instant.now();
                    } else {
                        pending.remove(signal.sessionId());
                    }
                }
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            log.warn("AI route status request interrupted");
        } catch (java.io.IOException failure) {
            log.warn("AI route status request failed: {}", failure.getClass().getSimpleName());
        }
    }
}
