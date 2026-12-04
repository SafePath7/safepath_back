package com.safepath.backend.route.deviation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.safepath.backend.auth.FirebaseAuthenticationFilter;
import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.config.SecurityConfig;
import com.safepath.backend.route.controller.RouteDeviationResponseController;
import com.safepath.backend.route.dto.RouteRequest.Coordinate;
import com.safepath.backend.route.exception.RouteExceptionHandler;
import com.safepath.backend.session.dto.SelectedRoute;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.user.UserService;
import com.safepath.backend.websocket.dto.LocationUpdateRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

class RouteDeviationResponseHttpTest {
    @Test
    void onlySessionOwnerCanSubmitValidResponse() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(TestConfig.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
            var tokens = context.getBean(FirebaseTokenService.class);
            var users = context.getBean(UserService.class);
            when(tokens.verifyIdToken("owner")).thenReturn("owner-uid");
            when(tokens.verifyIdToken("other")).thenReturn("other-uid");
            when(users.findUserIdByFirebaseUid("owner-uid")).thenReturn(Optional.of(1L));
            when(users.findUserIdByFirebaseUid("other-uid")).thenReturn(Optional.of(2L));
            var route = new SelectedRoute("FASTEST", List.of(new Coordinate(0.0, 0.0),
                    new Coordinate(0.0, 0.01)), 1000.0, 600.0, null, null);
            var session = new ActiveSession(UUID.randomUUID(), 1L, Instant.now(), route);
            context.getBean(ActiveSessionStore.class).saveSession(session);
            var service = context.getBean(RouteDeviationService.class);
            Instant at = Instant.parse("2026-11-28T12:00:00Z");
            for (int i = 0; i < 3; i++) service.observe(session,
                    new LocationUpdateRequest(0.001, 0.005, 5.0, at.plusSeconds(i)), "channel");
            var captor = ArgumentCaptor.forClass(Object.class);
            verify(context.getBean(SimpMessagingTemplate.class))
                    .convertAndSend(eq("/topic/connections/channel/route-deviation"), captor.capture());
            UUID questionId = ((RouteDeviationService.DeviationNotice) captor.getValue()).questionId();
            String url = "/api/safe-return/sessions/" + session.id() + "/route-deviation-responses";
            String body = "{\"questionId\":\"" + questionId + "\",\"answer\":\"NO\"}";
            mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
            mvc.perform(post(url).header("Authorization", "Bearer other").contentType(MediaType.APPLICATION_JSON)
                    .content(body)).andExpect(status().isNotFound());
            mvc.perform(post(url).header("Authorization", "Bearer owner").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"questionId\":\"" + questionId + "\"}")).andExpect(status().isBadRequest());
            mvc.perform(post(url).header("Authorization", "Bearer owner").contentType(MediaType.APPLICATION_JSON)
                    .content(body)).andExpect(status().isNoContent());
            mvc.perform(post(url).header("Authorization", "Bearer owner").contentType(MediaType.APPLICATION_JSON)
                    .content(body)).andExpect(status().isNoContent());
            mvc.perform(post(url).header("Authorization", "Bearer owner").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"questionId\":\"" + questionId + "\",\"answer\":\"YES\"}"))
                    .andExpect(status().isConflict());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, FirebaseAuthenticationFilter.class, RouteDeviationResponseController.class,
            RouteExceptionHandler.class, RouteDistanceCalculator.class, RouteDeviationService.class, ActiveSessionStore.class})
    static class TestConfig {
        @Bean FirebaseTokenService tokens() { return mock(FirebaseTokenService.class); }
        @Bean UserService users() { return mock(UserService.class); }
        @Bean SimpMessagingTemplate messaging() { return mock(SimpMessagingTemplate.class); }
        @Bean com.safepath.backend.notification.NotificationService notifications() { return mock(com.safepath.backend.notification.NotificationService.class); }
        @Bean com.safepath.backend.session.store.SelectedGuardianStore guardians() { return mock(com.safepath.backend.session.store.SelectedGuardianStore.class); }
        @Bean RouteStatusDelivery delivery() { return mock(RouteStatusDelivery.class); }
        @Bean com.safepath.backend.route.service.RouteService routes() { return mock(com.safepath.backend.route.service.RouteService.class); }
    }
}
