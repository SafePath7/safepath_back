package com.safepath.backend.risk;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.risk.dto.AdminRiskSessionSummaryResponse;
import com.safepath.backend.risk.dto.RiskEventDetailResponse;
import com.safepath.backend.risk.entity.RiskEvent;
import com.safepath.backend.risk.entity.RiskSessionSnapshot;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.repository.RiskSessionSnapshotRepository;
import com.safepath.backend.risk.service.AdminRiskSessionHistoryService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class AdminRiskSessionHistoryServiceTest {
    private static final long ADMIN_ID = 90L;
    private static final long OWNER_ID = 7L;
    private static final UUID SESSION_ID = UUID.fromString("03600000-0000-4000-8000-000000000001");
    private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 11, 29, 10, 0);
    private static final LocalDateTime ENDED_AT = STARTED_AT.plusMinutes(20);
    private static final Sort SESSION_SORT = Sort.by(Sort.Direction.DESC, "startedAt", "id");

    private final RiskSessionSnapshotRepository sessions = mock(RiskSessionSnapshotRepository.class);
    private final RiskEventRepository events = mock(RiskEventRepository.class);
    private final AdminRiskSessionHistoryService history = new AdminRiskSessionHistoryService(sessions, events);
    private final Actor admin = new Actor(ADMIN_ID, true);

    @Test
    void checksAdminBeforeListingAndMapsSessionsAcrossOwners() {
        var actor = mock(Actor.class);
        var page = PageRequest.of(0, 20, SESSION_SORT);
        var active = snapshot(SESSION_ID, OWNER_ID, "ACTIVE", null);
        var ended = snapshot(UUID.randomUUID(), OWNER_ID + 1, "ENDED", ENDED_AT);
        when(sessions.findAll(page)).thenReturn(new PageImpl<>(List.of(active, ended), page, 21));

        var result = history.getAllSessions(actor, 0, 20);

        var order = inOrder(actor, sessions);
        order.verify(actor).requireAdmin();
        order.verify(sessions).findAll(page);
        assertThat(result.hasNext()).isTrue();
        assertThat(result.items()).extracting(AdminRiskSessionSummaryResponse::userId)
                .containsExactly(OWNER_ID, OWNER_ID + 1);
        assertThat(result.items()).extracting(AdminRiskSessionSummaryResponse::sessionStatus)
                .containsExactly("ACTIVE", "ENDED");
        assertThat(result.items().getFirst().endedAt()).isNull();
        assertThat(result.items().getLast().endedAt()).isEqualTo(ENDED_AT);
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 100})
    void preservesListSizeBoundariesAndEmptyPage(int size) {
        var page = PageRequest.of(2, size, SESSION_SORT);
        when(sessions.findAll(page)).thenReturn(Page.empty(page));

        var result = history.getAllSessions(admin, 2, size);

        verify(sessions).findAll(page);
        assertThat(result.items()).isEmpty();
        assertThat(result.hasNext()).isFalse();
    }

    @Test
    void readsEventsWithSessionOwnerAfterAdminCheckAndMapsAllStates() {
        var actor = mock(Actor.class);
        var owned = storedSession();
        var expected = List.of(event(3, "PENDING"), event(2, "CONFIRMED"), event(1, "DISMISSED"));
        when(events.findByUserIdAndSessionId(eq(OWNER_ID), eq(SESSION_ID), any())).thenReturn(expected);

        var result = history.getAdminSessionDetail(actor, SESSION_ID, 0, 3);

        var order = inOrder(actor, sessions, events);
        order.verify(actor).requireAdmin();
        order.verify(sessions).findById(SESSION_ID);
        order.verify(events).findByUserIdAndSessionId(eq(OWNER_ID), eq(SESSION_ID), any());
        verifyNoMoreInteractions(events);
        assertThat(owned.getUserId()).isNotEqualTo(ADMIN_ID);
        assertThat(result.userId()).isEqualTo(OWNER_ID);
        assertThat(result.sessionId()).isEqualTo(SESSION_ID);
        assertThat(result.sessionStatus()).isEqualTo("ENDED");
        assertThat(result.endedAt()).isEqualTo(ENDED_AT);
        assertThat(result.events().items()).containsExactlyElementsOf(
                expected.stream().map(RiskEventDetailResponse::from).toList());
        assertThat(result.events().items()).extracting(RiskEventDetailResponse::status)
                .containsExactly("PENDING", "CONFIRMED", "DISMISSED");
        assertThat(result.events().hasNext()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"0,20", "1,20", "2,20", "1,1", "1,100"})
    void preservesLogicalOffsetAndFetchesOneExtraEvent(int page, int size) {
        storedSession();
        var rows = IntStream.rangeClosed(1, size + 1).mapToObj(id -> event(id, "PENDING")).toList();
        when(events.findByUserIdAndSessionId(eq(OWNER_ID), eq(SESSION_ID), any())).thenReturn(rows);

        var result = history.getAdminSessionDetail(admin, SESSION_ID, page, size);

        var request = ArgumentCaptor.forClass(Pageable.class);
        verify(events).findByUserIdAndSessionId(eq(OWNER_ID), eq(SESSION_ID), request.capture());
        assertThat(request.getValue().getOffset()).isEqualTo((long) page * size);
        assertThat(request.getValue().getPageSize()).isEqualTo(size + 1);
        assertThat(result.events().items()).extracting(RiskEventDetailResponse::id)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, size).mapToObj(id -> (long) id).toList());
        assertThat(result.events().hasNext()).isTrue();
    }

    @Test
    void returnsEmptyEventPageForExistingSession() {
        storedSession();
        when(events.findByUserIdAndSessionId(eq(OWNER_ID), eq(SESSION_ID), any())).thenReturn(List.of());

        var result = history.getAdminSessionDetail(admin, SESSION_ID, 3, 20);

        assertThat(result.events().items()).isEmpty();
        assertThat(result.events().hasNext()).isFalse();
    }

    @Test
    void reportsMissingSessionWithoutReadingEvents() {
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.empty());
        assertError(() -> history.getAdminSessionDetail(admin, SESSION_ID, 0, 20),
                HttpStatus.NOT_FOUND, "NOT_FOUND");
        verifyNoInteractions(events);
    }

    @Test
    void deniesNonAdminWithoutReadingAnyRecords() {
        var member = new Actor(OWNER_ID, false);
        assertError(() -> history.getAllSessions(member, 0, 20), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertError(() -> history.getAdminSessionDetail(member, SESSION_ID, 0, 20),
                HttpStatus.FORBIDDEN, "FORBIDDEN");
        verifyNoInteractions(sessions, events);
    }

    @Test
    void propagatesRoleOutageWithoutReadingAnyRecords() {
        var actor = mock(Actor.class);
        var error = new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ADMIN_ROLE_LOOKUP_UNAVAILABLE",
                "Test role lookup outage");
        doThrow(error).when(actor).requireAdmin();

        assertThatThrownBy(() -> history.getAllSessions(actor, 0, 20)).isSameAs(error);
        assertThatThrownBy(() -> history.getAdminSessionDetail(actor, SESSION_ID, 0, 20)).isSameAs(error);
        verifyNoInteractions(sessions, events);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "0,0", "0,101", "2147483647,20"})
    void rejectsInvalidPagingBeforeAnyRepositoryCall(int page, int size) {
        assertError(() -> history.getAllSessions(admin, page, size), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(() -> history.getAdminSessionDetail(admin, SESSION_ID, page, size),
                HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        verifyNoInteractions(sessions, events);
    }

    private static void assertError(Runnable call, HttpStatus status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ApiException.class, error -> {
            assertThat(error.status()).isEqualTo(status);
            assertThat(error.code()).isEqualTo(code);
        });
    }

    private RiskSessionSnapshot storedSession() {
        var session = snapshot(SESSION_ID, OWNER_ID, "ENDED", ENDED_AT);
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.of(session));
        return session;
    }

    private static RiskSessionSnapshot snapshot(UUID id, long userId, String state, LocalDateTime endedAt) {
        var session = mock(RiskSessionSnapshot.class);
        when(session.getId()).thenReturn(id);
        when(session.getUserId()).thenReturn(userId);
        when(session.getStartedAt()).thenReturn(STARTED_AT);
        when(session.getEndedAt()).thenReturn(endedAt);
        when(session.getStatus()).thenReturn(state);
        return session;
    }

    private static RiskEvent event(long id, String state) {
        var event = mock(RiskEvent.class);
        when(event.getId()).thenReturn(id);
        when(event.getUserId()).thenReturn(OWNER_ID);
        when(event.getSessionId()).thenReturn(SESSION_ID);
        when(event.getEventType()).thenReturn("SOUND");
        when(event.getDescription()).thenReturn("Test event");
        when(event.getStatus()).thenReturn(state);
        when(event.getDetectedAt()).thenReturn(STARTED_AT);
        when(event.getCreatedAt()).thenReturn(STARTED_AT);
        when(event.getUpdatedAt()).thenReturn(STARTED_AT);
        return event;
    }
}
