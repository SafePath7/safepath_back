package com.safepath.backend.risk;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.safepath.backend.auth.FirebaseAuthenticationFilter;
import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.common.exception.ApiExceptionHandler;
import com.safepath.backend.config.SecurityConfig;
import com.safepath.backend.risk.controller.RiskSessionHistoryController;
import com.safepath.backend.risk.entity.RiskSessionSnapshot;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.repository.RiskSessionSnapshotRepository;
import com.safepath.backend.risk.service.RiskSessionHistoryService;
import com.safepath.backend.user.UserService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RiskSessionHistoryController.class)
@ActiveProfiles("risk-history-mvc-test")
@Import({SecurityConfig.class, FirebaseAuthenticationFilter.class, CurrentUser.class,
        ApiExceptionHandler.class, RiskSessionHistoryService.class})
class RiskSessionHistoryControllerTest {
    private static final String SESSIONS = "/api/safe-return/sessions";
    private static final String HISTORY = SESSIONS + "/history";
    private static final long OWNER = 7L;
    private static final UUID SESSION_ID = UUID.fromString("4db54d04-5009-4069-a3ad-cc8c701426a8");

    @Autowired MockMvc mvc;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;
    @MockitoBean UserService users;
    @MockitoBean RiskSessionSnapshotRepository sessions;
    @MockitoBean RiskEventRepository events;

    @Test
    void listsAuthenticatedMembersHistoryWithDefaultPaging() throws Exception {
        authenticate();
        var page = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "startedAt", "id"));
        var owned = snapshot(OWNER);
        when(sessions.findByUserId(OWNER, page)).thenReturn(new SliceImpl<>(List.of(owned), page, true));

        mvc.perform(get(HISTORY).header("Authorization", "Bearer test-owner").param("userId", "99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sessionId").value(SESSION_ID.toString()))
                .andExpect(jsonPath("$.items[0].startedAt").exists())
                .andExpect(jsonPath("$.items[0].endedAt").value(nullValue()))
                .andExpect(jsonPath("$.items[0].sessionStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.hasNext").value(true));
        verify(sessions).findByUserId(OWNER, page);
        verifyNoInteractions(roles, events);
    }

    @Test
    void rendersEmptyHistoryAndPassesExplicitPaging() throws Exception {
        authenticate();
        var page = PageRequest.of(2, 100, Sort.by(Sort.Direction.DESC, "startedAt", "id"));
        when(sessions.findByUserId(OWNER, page)).thenReturn(new SliceImpl<>(List.of(), page, false));

        mvc.perform(get(HISTORY).header("Authorization", "Bearer test-owner").param("page", "2").param("size", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
        verify(sessions).findByUserId(OWNER, page);
    }

    @Test
    void rendersOwnedDetailWithDefaultNestedEventPage() throws Exception {
        authenticate();
        var owned = snapshot(OWNER);
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.of(owned));
        when(events.findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID), any())).thenReturn(List.of());

        mvc.perform(get(SESSIONS + "/{id}", SESSION_ID).header("Authorization", "Bearer test-owner"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(SESSION_ID.toString()))
                .andExpect(jsonPath("$.endedAt").value(nullValue()))
                .andExpect(jsonPath("$.events.items").isEmpty())
                .andExpect(jsonPath("$.events.hasNext").value(false));
        verify(events).findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID),
                org.mockito.ArgumentMatchers.<Pageable>argThat(page -> page.getPageSize() == 21 && page.getOffset() == 0));
    }

    @Test
    void rejectsUnauthenticatedRequestsBeforeRepositories() throws Exception {
        mvc.perform(get(HISTORY)).andExpect(status().isUnauthorized());
        mvc.perform(get(SESSIONS + "/{id}", SESSION_ID)).andExpect(status().isUnauthorized());
        verifyNoInteractions(sessions, events, tokens, users);
    }

    @Test
    void rejectsInvalidSessionId() throws Exception {
        authenticate();
        mvc.perform(get(SESSIONS + "/bad-uuid").header("Authorization", "Bearer test-owner"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(sessions, events);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "0,0", "0,101", "bad,20", "0,bad", "2147483647,20"})
    void rejectsInvalidPagingOnBothRoutes(String page, String size) throws Exception {
        authenticate();
        for (String path : List.of(HISTORY, SESSIONS + "/" + SESSION_ID)) {
            mvc.perform(get(path).header("Authorization", "Bearer test-owner")
                            .param("page", page).param("size", size))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        verifyNoInteractions(sessions, events);
    }

    @Test
    void returnsSameNotFoundBodyForMissingAndForeignSessions() throws Exception {
        authenticate();
        var foreign = snapshot(99L);
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.empty(), Optional.of(foreign));

        String missing = mvc.perform(get(SESSIONS + "/{id}", SESSION_ID).header("Authorization", "Bearer test-owner"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andReturn().getResponse().getContentAsString();

        mvc.perform(get(SESSIONS + "/{id}", SESSION_ID).header("Authorization", "Bearer test-owner"))
                .andExpect(status().isNotFound())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(missing));
        verifyNoInteractions(events, roles);
    }

    private void authenticate() {
        when(tokens.verifyIdToken("test-owner")).thenReturn("owner-uid");
        when(users.findUserIdByFirebaseUid("owner-uid")).thenReturn(Optional.of(OWNER));
    }

    private static RiskSessionSnapshot snapshot(long owner) {
        var snapshot = mock(RiskSessionSnapshot.class);
        when(snapshot.getId()).thenReturn(SESSION_ID);
        when(snapshot.getUserId()).thenReturn(owner);
        when(snapshot.getStartedAt()).thenReturn(LocalDateTime.of(2026, 11, 29, 10, 0));
        when(snapshot.getStatus()).thenReturn("ACTIVE");
        return snapshot;
    }
}
