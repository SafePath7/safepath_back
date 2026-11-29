package com.safepath.backend.risk;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.safepath.backend.auth.FirebaseAuthenticationFilter;
import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.common.exception.ApiExceptionHandler;
import com.safepath.backend.config.SecurityConfig;
import com.safepath.backend.guardian.entity.PermissionType;
import com.safepath.backend.guardian.service.GuardianRegistrationService;
import com.safepath.backend.risk.controller.AdminRiskSessionHistoryController;
import com.safepath.backend.risk.entity.RiskEvent;
import com.safepath.backend.risk.entity.RiskSessionSnapshot;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.repository.RiskSessionSnapshotRepository;
import com.safepath.backend.risk.service.AdminRiskSessionHistoryService;
import com.safepath.backend.user.UserService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminRiskSessionHistoryController.class)
@ActiveProfiles("admin-history-mvc-test")
@Import({SecurityConfig.class, FirebaseAuthenticationFilter.class, CurrentUser.class,
        ApiExceptionHandler.class, AdminRiskSessionHistoryService.class})
class AdminRiskSessionHistoryControllerTest {
    private static final String SESSIONS = "/api/admin/safe-return/sessions";
    private static final UUID SESSION_ID = UUID.fromString("03600000-0000-4000-8000-000000000001");
    private static final String DETAIL = SESSIONS + "/" + SESSION_ID;
    private static final long OWNER = 7L;
    private static final long CALLER = 90L;
    private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 11, 29, 10, 0);

    @Autowired MockMvc mvc;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;
    @MockitoBean UserService users;
    @MockitoBean GuardianRegistrationService guardians;
    @MockitoBean RiskSessionSnapshotRepository sessions;
    @MockitoBean RiskEventRepository events;

    @Test
    void listsDifferentOwnersWithDefaultPaging() throws Exception {
        authenticateAdmin();
        var owned = snapshot(SESSION_ID, OWNER, "ACTIVE");
        var other = snapshot(UUID.randomUUID(), OWNER + 1, "ENDED");
        var page = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "startedAt", "id"));
        when(sessions.findAll(page)).thenReturn(new PageImpl<>(List.of(owned, other), page, 2));

        mvc.perform(authenticatedGet(SESSIONS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sessionId").value(SESSION_ID.toString()))
                .andExpect(jsonPath("$.items[0].userId").value(7))
                .andExpect(jsonPath("$.items[0].startedAt").exists())
                .andExpect(jsonPath("$.items[0].endedAt").value(nullValue()))
                .andExpect(jsonPath("$.items[0].sessionStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.items[1].userId").value(8))
                .andExpect(jsonPath("$.items[1].sessionStatus").value("ENDED"))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.totalCount").doesNotExist());
        verify(sessions).findAll(page);
    }

    @Test
    void returnsEmptyListForEmptyAndOutOfRangePages() throws Exception {
        authenticateAdmin();
        var defaultPage = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "startedAt", "id"));
        var outOfRange = PageRequest.of(2, 100, Sort.by(Sort.Direction.DESC, "startedAt", "id"));
        when(sessions.findAll(defaultPage)).thenReturn(Page.empty(defaultPage));
        when(sessions.findAll(outOfRange)).thenReturn(new PageImpl<>(List.of(), outOfRange, 2));

        for (var request : List.of(authenticatedGet(SESSIONS),
                authenticatedGet(SESSIONS).param("page", "2").param("size", "100"))) {
            mvc.perform(request).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items").isEmpty())
                    .andExpect(jsonPath("$.hasNext").value(false));
        }
        verify(sessions).findAll(defaultPage);
        verify(sessions).findAll(outOfRange);
    }

    @Test
    void returnsDetailWithOwnerAndExistingEventFields() throws Exception {
        authenticateAdmin();
        var owned = snapshot(SESSION_ID, OWNER, "ACTIVE");
        var event = mock(RiskEvent.class);
        when(event.getId()).thenReturn(3L);
        when(event.getUserId()).thenReturn(OWNER);
        when(event.getSessionId()).thenReturn(SESSION_ID);
        when(event.getEventType()).thenReturn("SOUND");
        when(event.getDescription()).thenReturn("Test event");
        when(event.getStatus()).thenReturn("CONFIRMED");
        when(event.getDetectedAt()).thenReturn(STARTED_AT);
        when(event.getCreatedAt()).thenReturn(STARTED_AT);
        when(event.getUpdatedAt()).thenReturn(STARTED_AT);
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.of(owned));
        when(events.findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID), any())).thenReturn(List.of(event));

        mvc.perform(authenticatedGet(DETAIL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(SESSION_ID.toString()))
                .andExpect(jsonPath("$.userId").value(7))
                .andExpect(jsonPath("$.endedAt").value(nullValue()))
                .andExpect(jsonPath("$.events.hasNext").value(false))
                .andExpect(jsonPath("$.events.items[0].id").value(3))
                .andExpect(jsonPath("$.events.items[0].userId").value(7))
                .andExpect(jsonPath("$.events.items[0].sessionId").value(SESSION_ID.toString()))
                .andExpect(jsonPath("$.events.items[0].eventType").value("SOUND"))
                .andExpect(jsonPath("$.events.items[0].description").value("Test event"))
                .andExpect(jsonPath("$.events.items[0].status").value("CONFIRMED"))
                .andExpect(jsonPath("$.events.items[0].detectedAt").exists())
                .andExpect(jsonPath("$.events.items[0].createdAt").exists())
                .andExpect(jsonPath("$.events.items[0].updatedAt").exists());
        verify(events).findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID),
                argThat(page -> page.getOffset() == 0 && page.getPageSize() == 21));
    }

    @Test
    void returnsEmptyDetailEventPageWithExplicitPaging() throws Exception {
        authenticateAdmin();
        var owned = snapshot(SESSION_ID, OWNER, "ACTIVE");
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.of(owned));
        when(events.findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID), any())).thenReturn(List.of());

        mvc.perform(authenticatedGet(DETAIL).param("page", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.items").isEmpty())
                .andExpect(jsonPath("$.events.hasNext").value(false));
        verify(events).findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID),
                argThat(page -> page.getOffset() == 2 && page.getPageSize() == 2));
    }

    @Test
    void rejectsMissingAndInvalidTokens() throws Exception {
        when(tokens.verifyIdToken("invalid")).thenThrow(new BadCredentialsException("Invalid test token"));
        for (String path : List.of(SESSIONS, DETAIL)) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header("Authorization", "Bearer invalid")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(users, roles, sessions, events);
    }

    @Test
    void rejectsNonAdminOnBothRoutes() throws Exception {
        authenticateMember();
        when(roles.isAdmin("caller-uid")).thenReturn(false);
        for (String path : List.of(SESSIONS, DETAIL)) {
            mvc.perform(authenticatedGet(path)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        verifyNoInteractions(sessions, events);
    }

    @Test
    void locationPermissionDoesNotGrantAdminAccess() throws Exception {
        authenticateMember();
        when(roles.isAdmin("caller-uid")).thenReturn(false);
        when(guardians.hasGuardianPermission(OWNER, CALLER, PermissionType.LOCATION)).thenReturn(true);
        for (String path : List.of(SESSIONS, DETAIL)) {
            mvc.perform(authenticatedGet(path)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(guardians, sessions, events);
    }

    @Test
    void rejectsUnmappedFirebaseMember() throws Exception {
        when(tokens.verifyIdToken("caller-token")).thenReturn("caller-uid");
        when(users.findUserIdByFirebaseUid("caller-uid")).thenReturn(Optional.empty());
        for (String path : List.of(SESSIONS, DETAIL)) {
            mvc.perform(authenticatedGet(path)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }
        verifyNoInteractions(roles, sessions, events);
    }

    @Test
    void returnsUnavailableWhenRoleLookupFails() throws Exception {
        authenticateMember();
        when(roles.isAdmin("caller-uid")).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "ADMIN_ROLE_LOOKUP_UNAVAILABLE", "Test role lookup outage"));
        for (String path : List.of(SESSIONS, DETAIL)) {
            mvc.perform(authenticatedGet(path)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("ADMIN_ROLE_LOOKUP_UNAVAILABLE"));
        }
        verifyNoInteractions(sessions, events);
    }

    @Test
    void rejectsInvalidUuidBeforeRecordsAreRead() throws Exception {
        authenticateAdmin();
        mvc.perform(authenticatedGet(SESSIONS + "/not-a-uuid")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(sessions, events);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "0,0", "0,101", "bad,20", "0,bad", "2147483647,20"})
    void rejectsInvalidPagingBeforeRecordsAreRead(String page, String size) throws Exception {
        authenticateAdmin();
        for (String path : List.of(SESSIONS, DETAIL)) {
            mvc.perform(authenticatedGet(path).param("page", page).param("size", size))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        verifyNoInteractions(sessions, events);
    }

    @Test
    void returnsNotFoundForMissingSession() throws Exception {
        authenticateAdmin();
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.empty());
        mvc.perform(authenticatedGet(DETAIL)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        verifyNoInteractions(events);
    }

    private void authenticateMember() {
        when(tokens.verifyIdToken("caller-token")).thenReturn("caller-uid");
        when(users.findUserIdByFirebaseUid("caller-uid")).thenReturn(Optional.of(CALLER));
    }

    private void authenticateAdmin() {
        authenticateMember();
        when(roles.isAdmin("caller-uid")).thenReturn(true);
    }

    private static MockHttpServletRequestBuilder authenticatedGet(String path) {
        return get(path).header("Authorization", "Bearer caller-token");
    }

    private static RiskSessionSnapshot snapshot(UUID sessionId, long userId, String state) {
        var snapshot = mock(RiskSessionSnapshot.class);
        when(snapshot.getId()).thenReturn(sessionId);
        when(snapshot.getUserId()).thenReturn(userId);
        when(snapshot.getStartedAt()).thenReturn(STARTED_AT);
        when(snapshot.getStatus()).thenReturn(state);
        if ("ENDED".equals(state)) {
            when(snapshot.getEndedAt()).thenReturn(STARTED_AT.plusMinutes(20));
        }
        return snapshot;
    }
}
