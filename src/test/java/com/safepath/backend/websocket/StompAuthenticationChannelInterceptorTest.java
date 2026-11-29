package com.safepath.backend.websocket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.user.UserService;
import java.util.Optional;
import java.util.Map;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.AccessDeniedException;

class StompAuthenticationChannelInterceptorTest {
    private final FirebaseTokenService tokens = org.mockito.Mockito.mock(FirebaseTokenService.class);
    private final UserService users = org.mockito.Mockito.mock(UserService.class);
    private final InMemoryChannelRegistry registry = org.mockito.Mockito.mock(InMemoryChannelRegistry.class);
    private final StompAuthenticationChannelInterceptor interceptor = new StompAuthenticationChannelInterceptor(tokens, users, registry);

    @Test
    void bindsVerifiedUserToConnectSession() {
        when(tokens.verifyIdToken("firebase-token")).thenReturn("firebase-uid");
        when(users.findUserIdByFirebaseUid("firebase-uid")).thenReturn(Optional.of(42L));
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer firebase-token");
        accessor.setSessionAttributes(new HashMap<>());

        Message<?> authenticated = interceptor.preSend(message(accessor), null);
        Authentication principal = (Authentication) StompHeaderAccessor.wrap(authenticated).getUser();
        assertEquals(42L, principal.getPrincipal());
    }

    @Test
    void rejectsConnectWithoutBearerToken() {
        assertThrows(BadCredentialsException.class,
                () -> interceptor.preSend(message(StompHeaderAccessor.create(StompCommand.CONNECT)), null));
    }

    @Test
    void joinsChannelBeforeLocationSubscriptionReachesBroker() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setSessionId("guardian-session");
        accessor.setDestination("/topic/connections/channel-1/locations");
        accessor.setSessionAttributes(Map.of(StompAuthenticationChannelInterceptor.AUTHENTICATED_USER_ID, 2L));

        interceptor.preSend(message(accessor), null);

        verify(registry).join("channel-1", 2L, "guardian-session");
    }

    @Test
    void protectsPrivateRouteNotificationDestinations() {
        StompHeaderAccessor direct = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        direct.setDestination("/topic/connections/channel/route-deviation");
        direct.setSessionId("guardian");
        direct.setSessionAttributes(Map.of(StompAuthenticationChannelInterceptor.AUTHENTICATED_USER_ID, 2L));
        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message(direct), null));

        StompHeaderAccessor unauthenticated = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        unauthenticated.setDestination("/topic/connections/channel/route-deviation");
        assertThrows(BadCredentialsException.class, () -> interceptor.preSend(message(unauthenticated), null));

        StompHeaderAccessor authenticated = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        authenticated.setDestination("/topic/connections/channel/route-deviation");
        authenticated.setSessionId("owner");
        authenticated.setSessionAttributes(Map.of(StompAuthenticationChannelInterceptor.AUTHENTICATED_USER_ID, 1L));
        when(registry.isLocationPublisher("channel", 1L)).thenReturn(true);
        interceptor.preSend(message(authenticated), null);
    }

    private Message<byte[]> message(StompHeaderAccessor accessor) {
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
