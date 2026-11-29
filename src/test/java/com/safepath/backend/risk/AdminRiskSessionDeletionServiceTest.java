package com.safepath.backend.risk;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.risk.entity.RiskEvent;
import com.safepath.backend.risk.entity.RiskEventMedia;
import com.safepath.backend.risk.entity.RiskSessionSnapshot;
import com.safepath.backend.risk.repository.RiskEventMediaRepository;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.repository.RiskSessionSnapshotRepository;
import com.safepath.backend.risk.service.AdminRiskSessionDeletionService;
import com.safepath.backend.risk.service.EventMediaService;
import com.safepath.backend.risk.service.RiskSessionBridge;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.user.UserService;
import com.safepath.backend.user.entity.User;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminRiskSessionDeletionServiceTest {
    private static final UUID SESSION_ID = UUID.fromString("03600000-0000-4000-8000-000000000001");
    private static final long OWNER = 7L;
    private static final long CALLER = 90L;

    @Mock RiskSessionSnapshotRepository sessions;
    @Mock RiskEventRepository events;
    @Mock RiskEventMediaRepository medias;
    @Mock RiskSessionBridge bridge;
    @Mock EventMediaService mediaService;
    @Mock EntityManager entityManager;
    @Mock TypedQuery<Long> ownerQuery;
    @Mock UserService users;
    @Mock FirebaseAdminRoleLookup roles;

    @ParameterizedTest
    @ValueSource(strings = {"member", "guardian"})
    void rejectsNonAdminsBeforeAccessingSessionData(String uid) {
        var actor = actor(uid);
        expectError(actor, HttpStatus.FORBIDDEN, "FORBIDDEN");
        verify(roles).isAdmin(uid);
        verifyNoInteractions(sessions, events, medias, bridge, mediaService, entityManager);
    }

    @Test
    void propagatesRoleLookupFailureBeforeAccessingSessionData() {
        var actor = actor("admin");
        var failure = new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ADMIN_ROLE_LOOKUP_UNAVAILABLE", "Unavailable");
        when(roles.isAdmin("admin")).thenThrow(failure);

        assertThatThrownBy(() -> service().deleteSession(actor, SESSION_ID)).isSameAs(failure);
        verifyNoInteractions(sessions, events, medias, bridge, mediaService, entityManager);
    }

    @Test
    void returnsNotFoundWhenOwnerLookupFindsNoSession() {
        stubOwnerQuery();

        expectError(new Actor(CALLER, true), HttpStatus.NOT_FOUND, "NOT_FOUND");
        verifyNoInteractions(sessions, bridge, events, medias, mediaService);
    }

    @Test
    void returnsNotFoundWhenOwnerDisappearsBeforeLocking() {
        stubOwnerQuery();
        when(ownerQuery.getSingleResultOrNull()).thenReturn(OWNER);

        expectError(new Actor(CALLER, true), HttpStatus.NOT_FOUND, "NOT_FOUND");
        verify(entityManager).find(User.class, OWNER, LockModeType.PESSIMISTIC_WRITE);
        verifyNoInteractions(sessions, bridge, events, medias, mediaService);
    }

    @Test
    void returnsNotFoundWhenSessionDisappearsAfterOwnerLock() {
        stubOwnerLock();
        when(sessions.findForUpdateById(SESSION_ID)).thenReturn(Optional.empty());

        expectError(new Actor(CALLER, true), HttpStatus.NOT_FOUND, "NOT_FOUND");
        var order = inOrder(entityManager, sessions);
        order.verify(entityManager).find(User.class, OWNER, LockModeType.PESSIMISTIC_WRITE);
        order.verify(sessions).findForUpdateById(SESSION_ID);
        verifyNoInteractions(bridge, events, medias, mediaService);
    }

    @Test
    void returnsNotFoundWhenLockedSessionOwnerDiffersFromLookup() {
        stubOwnerLock();
        var session = mock(RiskSessionSnapshot.class);
        when(session.getUserId()).thenReturn(OWNER + 1);
        when(sessions.findForUpdateById(SESSION_ID)).thenReturn(Optional.of(session));

        expectError(new Actor(CALLER, true), HttpStatus.NOT_FOUND, "NOT_FOUND");
        verifyNoInteractions(bridge, events, medias, mediaService);
    }

    @Test
    void rejectsActiveSnapshotWithoutDeletingAnything() {
        snapshot("ACTIVE");
        expectError(new Actor(CALLER, true), HttpStatus.CONFLICT, "CONFLICT");
        verify(sessions).findForUpdateById(SESSION_ID);
        verifyNoMoreInteractions(sessions);
        verifyNoInteractions(bridge, events, medias, mediaService);
    }

    @Test
    void rejectsEndedSnapshotWhileSessionIsStillActiveInMemory() {
        snapshot(RiskSessionSnapshot.ENDED);
        when(bridge.findActiveSession(SESSION_ID)).thenReturn(Optional.of(mock(ActiveSession.class)));

        expectError(new Actor(CALLER, true), HttpStatus.CONFLICT, "CONFLICT");
        var order = inOrder(sessions, bridge);
        order.verify(sessions).findForUpdateById(SESSION_ID);
        order.verify(bridge).findActiveSession(SESSION_ID);
        verifyNoMoreInteractions(sessions, bridge);
        verifyNoInteractions(events, medias, mediaService);
    }

    @Test
    void deletesEndedSessionWithoutEventsAndReturnsNotFoundOnRepeat() {
        var session = snapshot(RiskSessionSnapshot.ENDED);
        when(ownerQuery.getSingleResultOrNull()).thenReturn(OWNER).thenReturn(null);
        when(session.getUserId()).thenReturn(OWNER);
        when(events.findByUserIdAndSessionId(OWNER, SESSION_ID, Pageable.unpaged())).thenReturn(List.of());
        var actor = new Actor(CALLER, true);

        service().deleteSession(actor, SESSION_ID);
        expectError(actor, HttpStatus.NOT_FOUND, "NOT_FOUND");

        var order = inOrder(sessions, bridge, events);
        order.verify(sessions).findForUpdateById(SESSION_ID);
        order.verify(bridge).findActiveSession(SESSION_ID);
        order.verify(events).findByUserIdAndSessionId(OWNER, SESSION_ID, Pageable.unpaged());
        order.verify(events).deleteAll(List.of());
        order.verify(events).flush();
        order.verify(sessions).delete(session);
        order.verify(sessions).flush();
        verifyNoMoreInteractions(sessions, bridge, events);
        verifyNoInteractions(medias, mediaService);
    }

    @Test
    void deletesAllStatusesInLockOrderAndDelegatesMediaInGlobalIdOrder() {
        var actor = actor("admin");
        when(roles.isAdmin("admin")).thenReturn(true);
        var session = snapshot(RiskSessionSnapshot.ENDED);
        when(session.getUserId()).thenReturn(OWNER);
        var pending = event(session, 10L, "PENDING");
        var confirmed = event(session, 20L, "CONFIRMED");
        var dismissed = event(session, 30L, "DISMISSED");
        when(events.findByUserIdAndSessionId(OWNER, SESSION_ID, Pageable.unpaged()))
                .thenReturn(List.of(dismissed, pending, confirmed));
        var first = media(20L, 5L, null);
        var second = media(10L, 8L, "second-key");
        var third = media(20L, 11L, "third-key");
        when(medias.findByEventIdOrderById(10L)).thenReturn(List.of(second));
        when(medias.findByEventIdOrderById(20L)).thenReturn(List.of(first, third));
        when(medias.findByEventIdOrderById(30L)).thenReturn(List.of());

        service().deleteSession(actor, SESSION_ID);

        var order = inOrder(roles, sessions, bridge, events, medias, entityManager, ownerQuery, mediaService);
        order.verify(roles).isAdmin("admin");
        order.verify(entityManager).createQuery(
                "SELECT s.userId FROM RiskSessionSnapshot s WHERE s.id = :id", Long.class);
        order.verify(ownerQuery).setParameter("id", SESSION_ID);
        order.verify(ownerQuery).getSingleResultOrNull();
        order.verify(entityManager).find(User.class, OWNER, LockModeType.PESSIMISTIC_WRITE);
        order.verify(sessions).findForUpdateById(SESSION_ID);
        order.verify(bridge).findActiveSession(SESSION_ID);
        order.verify(events).findByUserIdAndSessionId(OWNER, SESSION_ID, Pageable.unpaged());
        order.verify(events).findForUpdateById(10L);
        order.verify(events).findForUpdateById(20L);
        order.verify(events).findForUpdateById(30L);
        order.verify(medias).findByEventIdOrderById(10L);
        order.verify(medias).findByEventIdOrderById(20L);
        order.verify(medias).findByEventIdOrderById(30L);
        order.verify(entityManager).detach(first);
        order.verify(mediaService).deleteEventMedia(actor, 20L, 5L);
        order.verify(entityManager).detach(second);
        order.verify(mediaService).deleteEventMedia(actor, 10L, 8L);
        order.verify(entityManager).detach(third);
        order.verify(mediaService).deleteEventMedia(actor, 20L, 11L);
        order.verify(events).deleteAll(List.of(pending, confirmed, dismissed));
        order.verify(events).flush();
        order.verify(sessions).delete(session);
        order.verify(sessions).flush();
        verifyNoMoreInteractions(roles, sessions, bridge, events, medias, entityManager, mediaService);
    }

    @Test
    void acquiresLocksAndDeletesEventsBeyondTheHistoryPageLimit() {
        var session = snapshot(RiskSessionSnapshot.ENDED);
        when(session.getUserId()).thenReturn(OWNER);
        var all = new ArrayList<RiskEvent>();
        for (long id = 1; id <= 105; id++) {
            all.add(event(session, id, "PENDING"));
        }
        when(events.findByUserIdAndSessionId(OWNER, SESSION_ID, Pageable.unpaged())).thenReturn(all.reversed());

        service().deleteSession(new Actor(CALLER, true), SESSION_ID);

        var order = inOrder(events);
        for (long id = 1; id <= 105; id++) {
            order.verify(events).findForUpdateById(id);
        }
        order.verify(events).deleteAll(all);
        verifyNoInteractions(mediaService);
    }

    @Test
    void propagatesStorageFailureAndStopsBeforeFurtherDeletes() {
        var session = snapshot(RiskSessionSnapshot.ENDED);
        when(session.getUserId()).thenReturn(OWNER);
        var event = event(session, 10L, "PENDING");
        var first = media(10L, 5L, "first-key");
        var second = media(10L, 8L, "second-key");
        var actor = new Actor(CALLER, true);
        var failure = new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "MEDIA_STORAGE_ERROR", "Storage failure");
        when(events.findByUserIdAndSessionId(OWNER, SESSION_ID, Pageable.unpaged())).thenReturn(List.of(event));
        when(medias.findByEventIdOrderById(10L)).thenReturn(List.of(first, second));
        doThrow(failure).when(mediaService).deleteEventMedia(actor, 10L, 5L);

        assertThatThrownBy(() -> service().deleteSession(actor, SESSION_ID)).isSameAs(failure);
        verify(sessions).findForUpdateById(SESSION_ID);
        verify(events).findByUserIdAndSessionId(OWNER, SESSION_ID, Pageable.unpaged());
        verify(events).findForUpdateById(10L);
        verify(medias).findByEventIdOrderById(10L);
        var order = inOrder(entityManager, mediaService);
        order.verify(entityManager).detach(first);
        order.verify(mediaService).deleteEventMedia(actor, 10L, 5L);
        verifyNoMoreInteractions(sessions, events, medias, entityManager, mediaService);
    }

    private AdminRiskSessionDeletionService service() {
        return new AdminRiskSessionDeletionService(sessions, events, medias, bridge, mediaService, entityManager);
    }

    private Actor actor(String uid) {
        when(users.findUserIdByFirebaseUid(uid)).thenReturn(Optional.of(CALLER));
        return new CurrentUser(users, roles).resolve(UsernamePasswordAuthenticationToken.authenticated(uid, null, List.of()));
    }

    private RiskSessionSnapshot snapshot(String status) {
        var session = mock(RiskSessionSnapshot.class);
        stubOwnerLock();
        when(session.getUserId()).thenReturn(OWNER);
        when(session.getStatus()).thenReturn(status);
        when(sessions.findForUpdateById(SESSION_ID)).thenReturn(Optional.of(session));
        return session;
    }

    private void stubOwnerQuery() {
        when(entityManager.createQuery(
                "SELECT s.userId FROM RiskSessionSnapshot s WHERE s.id = :id", Long.class)).thenReturn(ownerQuery);
        when(ownerQuery.setParameter("id", SESSION_ID)).thenReturn(ownerQuery);
    }

    private void stubOwnerLock() {
        stubOwnerQuery();
        when(ownerQuery.getSingleResultOrNull()).thenReturn(OWNER);
        when(entityManager.find(User.class, OWNER, LockModeType.PESSIMISTIC_WRITE)).thenReturn(mock(User.class));
    }

    private RiskEvent event(RiskSessionSnapshot session, long id, String status) {
        var event = new RiskEvent(session, "SOUND", "Detected", LocalDateTime.of(2026, 11, 29, 10, 0));
        event.changeStatus(status);
        ReflectionTestUtils.setField(event, "id", id);
        when(events.findForUpdateById(id)).thenReturn(Optional.of(event));
        return event;
    }

    private static RiskEventMedia media(long eventId, long id, String storageUrl) {
        var media = new RiskEventMedia(eventId, "AUDIO", "sample.wav", storageUrl);
        ReflectionTestUtils.setField(media, "id", id);
        return media;
    }

    private void expectError(Actor actor, HttpStatus status, String code) {
        assertThatThrownBy(() -> service().deleteSession(actor, SESSION_ID))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.status()).isEqualTo(status);
                    assertThat(error.code()).isEqualTo(code);
                });
    }
}
