package com.safepath.backend.websocket;

import com.safepath.backend.route.deviation.RouteDeviationService;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import com.safepath.backend.websocket.dto.LocationUpdateResponse;
import com.safepath.backend.session.service.SafeReturnSessionService;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.SendTo;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Controller;

@Controller
public class LocationUpdateController {
    private final InMemoryChannelRegistry channelRegistry;
    private final SafeReturnSessionService sessionService;
    private final RouteDeviationService deviationService;

    public LocationUpdateController(InMemoryChannelRegistry channelRegistry, SafeReturnSessionService sessionService, RouteDeviationService deviationService) {
        this.channelRegistry = channelRegistry;
        this.sessionService = sessionService;
        this.deviationService = deviationService;
    }

    @MessageMapping("/connections/{connectionId}/locations")
    @SendTo("/topic/connections/{connectionId}/locations")
    public LocationUpdateResponse relay(
            @DestinationVariable String connectionId,
            @Valid LocationUpdateRequest request,
            SimpMessageHeaderAccessor headerAccessor) {
        if (!channelRegistry.exists(connectionId)) {
            throw new IllegalArgumentException("Unknown WebSocket channel");
        }
        Long participantId = channelRegistry.participantIdForSession(connectionId, headerAccessor.getSessionId())
                .orElseThrow(() -> new IllegalArgumentException("WebSocket session has not joined this channel"));
        if (!channelRegistry.isLocationPublisher(connectionId, participantId)) {
            throw new IllegalArgumentException("Only the channel user may publish location updates");
        }
        var session = sessionService.getSessionForOwnerChannel(connectionId, participantId);
        deviationService.observe(session, request, connectionId);
        return new LocationUpdateResponse(
                connectionId,
                String.valueOf(participantId),
                request.latitude(),
                request.longitude(),
                request.accuracyMeters(),
                request.capturedAt(),
                Instant.now(),
                session.safetyStatus());
    }
}
