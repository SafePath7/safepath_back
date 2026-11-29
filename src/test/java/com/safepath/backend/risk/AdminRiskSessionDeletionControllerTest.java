package com.safepath.backend.risk;

import java.util.Optional;
import java.util.UUID;

import com.safepath.backend.auth.FirebaseAuthenticationFilter;
import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.common.exception.ApiExceptionHandler;
import com.safepath.backend.config.SecurityConfig;
import com.safepath.backend.guardian.service.GuardianRegistrationService;
import com.safepath.backend.risk.controller.AdminRiskSessionHistoryController;
import com.safepath.backend.risk.service.AdminRiskSessionDeletionService;
import com.safepath.backend.risk.service.AdminRiskSessionHistoryService;
import com.safepath.backend.user.UserService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminRiskSessionHistoryController.class)
@ActiveProfiles("admin-deletion-mvc-test")
@Import({SecurityConfig.class, FirebaseAuthenticationFilter.class, CurrentUser.class, ApiExceptionHandler.class})
class AdminRiskSessionDeletionControllerTest {
    private static final UUID SESSION_ID = UUID.fromString("03600000-0000-4000-8000-000000000001");
    private static final String SESSIONS = "/api/admin/safe-return/sessions/";
    private static final long CALLER = 90L;

    @Autowired MockMvc mvc;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;
    @MockitoBean UserService users;
    @MockitoBean GuardianRegistrationService guardians;
    @MockitoBean AdminRiskSessionHistoryService history;
    @MockitoBean AdminRiskSessionDeletionService deletion;

    @Test
    void adminDeletesWithNoRequestOrResponseBody() throws Exception {
        authenticate("admin");
        when(roles.isAdmin("admin")).thenReturn(true);
        checkRoleAtServiceBoundary();

        mvc.perform(delete(SESSIONS + SESSION_ID).header(HttpHeaders.AUTHORIZATION, "Bearer token"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        verify(deletion).deleteSession(new Actor(CALLER, true), SESSION_ID);
        verify(roles).isAdmin("admin");
    }

    @Test
    void rejectsMissingAuthorizationHeader() throws Exception {
        mvc.perform(delete(SESSIONS + SESSION_ID)).andExpect(status().isUnauthorized());
        verifyNoInteractions(tokens, users, roles, deletion);
    }

    @Test
    void rejectsInvalidFirebaseToken() throws Exception {
        when(tokens.verifyIdToken("invalid")).thenThrow(new BadCredentialsException("Invalid token"));
        mvc.perform(delete(SESSIONS + SESSION_ID).header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(users, roles, deletion);
    }

    @ParameterizedTest
    @ValueSource(strings = {"member", "guardian"})
    void mapsNonAdminRejectionFromServiceBoundary(String uid) throws Exception {
        authenticate(uid);
        checkRoleAtServiceBoundary();

        mvc.perform(delete(SESSIONS + SESSION_ID).header(HttpHeaders.AUTHORIZATION, "Bearer token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        verify(roles).isAdmin(uid);
    }

    @Test
    void mapsUnavailableAdminRoleLookup() throws Exception {
        authenticate("admin");
        when(roles.isAdmin("admin")).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "ADMIN_ROLE_LOOKUP_UNAVAILABLE", "Admin role lookup unavailable"));
        checkRoleAtServiceBoundary();

        mvc.perform(delete(SESSIONS + SESSION_ID).header(HttpHeaders.AUTHORIZATION, "Bearer token"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ADMIN_ROLE_LOOKUP_UNAVAILABLE"));
    }

    @Test
    void rejectsUnregisteredFirebaseUser() throws Exception {
        when(tokens.verifyIdToken("token")).thenReturn("unregistered");
        when(users.findUserIdByFirebaseUid("unregistered")).thenReturn(Optional.empty());

        mvc.perform(delete(SESSIONS + SESSION_ID).header(HttpHeaders.AUTHORIZATION, "Bearer token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        verifyNoInteractions(roles, deletion);
    }

    @Test
    void rejectsMalformedUuidBeforeDelegation() throws Exception {
        when(tokens.verifyIdToken("token")).thenReturn("admin");
        mvc.perform(delete(SESSIONS + "not-a-uuid").header(HttpHeaders.AUTHORIZATION, "Bearer token"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(users, roles, deletion);
    }

    @ParameterizedTest
    @CsvSource({
            "404, NOT_FOUND, Missing session",
            "404, NOT_FOUND, Already deleted session",
            "409, CONFLICT, Active snapshot",
            "409, CONFLICT, Active in-memory session",
            "500, MEDIA_STORAGE_ERROR, Media storage failure"
    })
    void mapsDeletionServiceErrors(int httpStatus, String code, String detail) throws Exception {
        authenticate("admin");
        doThrow(new ApiException(HttpStatus.valueOf(httpStatus), code, detail))
                .when(deletion).deleteSession(any(Actor.class), eq(SESSION_ID));

        mvc.perform(delete(SESSIONS + SESSION_ID).header(HttpHeaders.AUTHORIZATION, "Bearer token"))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.detail").value(detail));
    }

    private void authenticate(String uid) {
        when(tokens.verifyIdToken("token")).thenReturn(uid);
        when(users.findUserIdByFirebaseUid(uid)).thenReturn(Optional.of(CALLER));
    }

    private void checkRoleAtServiceBoundary() {
        doAnswer(call -> {
            call.getArgument(0, Actor.class).requireAdmin();
            return null;
        }).when(deletion).deleteSession(any(Actor.class), eq(SESSION_ID));
    }
}
