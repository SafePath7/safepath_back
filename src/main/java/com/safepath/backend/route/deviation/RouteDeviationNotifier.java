package com.safepath.backend.route.deviation;

import com.safepath.backend.route.deviation.RouteDeviationService.DeviationNotice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;

final class RouteDeviationNotifier {
    private static final Logger log = LoggerFactory.getLogger(RouteDeviationNotifier.class);
    private final SimpMessagingTemplate messaging;

    RouteDeviationNotifier(SimpMessagingTemplate messaging) {
        this.messaging = messaging;
    }

    void notifyOwner(String channelId, DeviationNotice notice) {
        try {
            messaging.convertAndSend("/topic/connections/" + channelId + "/route-deviation", notice);
        } catch (RuntimeException failure) {
            log.warn("Route deviation notification failed for session {}", notice.sessionId(), failure);
        }
    }
}
