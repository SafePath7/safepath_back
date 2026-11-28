package com.safepath.backend.risk;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.risk.dto.RiskEventDetailResponse;
import com.safepath.backend.risk.entity.RiskEvent;
import com.safepath.backend.risk.entity.RiskSessionSnapshot;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.repository.RiskSessionSnapshotRepository;
import com.safepath.backend.risk.service.RiskSessionHistoryService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RiskSessionHistoryServiceTest {
    private static final long OWNER = 7L;
    private static final UUID SESSION_ID = UUID.randomUUID();
    private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 11, 29, 10, 0);
    private static final LocalDateTime ENDED_AT = STARTED_AT.plusMinutes(20);

    private final RiskSessionSnapshotRepository sessions = mock(RiskSessionSnapshotRepository.class);
    private final RiskEventRepository events = mock(RiskEventRepository.class);
    private final RiskSessionHistoryService history = new RiskSessionHistoryService(sessions, events);

    @Test
    void listsOnlyUsingOwnerIdAndRequestedStableSort() {
        var page = PageRequest.of(3, 2, Sort.by(Sort.Direction.DESC, "startedAt", "id"));
        var active = snapshot(OWNER, "ACTIVE", null);
        var ended = snapshot(OWNER, "ENDED", ENDED_AT);
        when(sessions.findByUserId(OWNER, page)).thenReturn(new SliceImpl<>(List.of(active, ended), page, true));

        var response = history.getMySessionHistory(OWNER, 3, 2);

        verify(sessions).findByUserId(OWNER, page);
        assertThat(response.hasNext()).isTrue();
        assertThat(response.items()).hasSize(2);
        assertThat(response.items().get(0).sessionId()).isEqualTo(SESSION_ID);
        assertThat(response.items().get(0).startedAt()).isEqualTo(STARTED_AT);
        assertThat(response.items().get(0).sessionStatus()).isEqualTo("ACTIVE");
        assertThat(response.items().get(0).endedAt()).isNull();
        assertThat(response.items().get(1).sessionStatus()).isEqualTo("ENDED");
        assertThat(response.items().get(1).endedAt()).isEqualTo(ENDED_AT);
    }

    @Test
    void mapsEmptySliceToEmptyFinalPage() {
        when(sessions.findByUserId(eq(OWNER), any())).thenReturn(new SliceImpl<>(List.of()));
        var response = history.getMySessionHistory(OWNER, 0, 20);
        assertThat(response.items()).isEmpty();
        assertThat(response.hasNext()).isFalse();
    }

    @Test
    void mapsAllEventStatesUsingExistingResponseFields() {
        var session = ownedSession();
        var riskEvents = List.of(event(session, 3, "PENDING"), event(session, 2, "CONFIRMED"),
                event(session, 1, "DISMISSED"));
        when(events.findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID), any())).thenReturn(riskEvents);

        var response = history.getSessionDetail(OWNER, SESSION_ID, 0, 3);

        assertThat(response.sessionId()).isEqualTo(SESSION_ID);
        assertThat(response.startedAt()).isEqualTo(STARTED_AT);
        assertThat(response.endedAt()).isEqualTo(ENDED_AT);
        assertThat(response.sessionStatus()).isEqualTo("ENDED");
        assertThat(response.events().items()).containsExactlyElementsOf(
                riskEvents.stream().map(RiskEventDetailResponse::from).toList());
        assertThat(response.events().items()).extracting(RiskEventDetailResponse::status)
                .containsExactly("PENDING", "CONFIRMED", "DISMISSED");
        assertThat(response.events().hasNext()).isFalse();
    }

    @Test
    void returnsEmptyEventPageForOwnedSession() {
        ownedSession();
        when(events.findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID), any())).thenReturn(List.of());

        var response = history.getSessionDetail(OWNER, SESSION_ID, 5, 20);

        assertThat(response.events().items()).isEmpty();
        assertThat(response.events().hasNext()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void keepsLogicalEventOffsetWhileFetchingOneExtraRow(int page) {
        var session = ownedSession();
        var riskEvents = IntStream.rangeClosed(1, 21).mapToObj(id -> event(session, id, "PENDING")).toList();
        when(events.findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID), any())).thenReturn(riskEvents);

        var response = history.getSessionDetail(OWNER, SESSION_ID, page, 20);

        var pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(events).findByUserIdAndSessionId(eq(OWNER), eq(SESSION_ID), pageable.capture());
        assertThat(pageable.getValue().getOffset()).isEqualTo(20L * page);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(21);
        assertThat(response.events().items()).extracting(RiskEventDetailResponse::id)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 20).mapToObj(id -> (long) id).toList());
        assertThat(response.events().hasNext()).isTrue();
    }

    @Test
    void rejectsMissingSessionWithoutReadingEvents() {
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.empty());
        assertNotFound(OWNER);
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(longs = {8L, 9L, 10L})
    void rejectsEveryNonOwnerWithoutReadingEvents(long callerId) {
        var foreign = snapshot(OWNER, "ENDED", ENDED_AT);
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.of(foreign));
        assertNotFound(callerId);
        verifyNoInteractions(events);
    }

    @Test
    void rejectsOffsetOutsideJpaRangeBeforeAnyRepositoryCall() {
        assertThatThrownBy(() -> history.getMySessionHistory(OWNER, Integer.MAX_VALUE, 20))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> history.getSessionDetail(OWNER, SESSION_ID, Integer.MAX_VALUE, 20))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verifyNoInteractions(sessions, events);
    }

    private void assertNotFound(long caller) {
        assertThatThrownBy(() -> history.getSessionDetail(caller, SESSION_ID, 0, 20))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(error.code()).isEqualTo("NOT_FOUND");
                });
    }

    private RiskSessionSnapshot ownedSession() {
        var session = snapshot(OWNER, "ENDED", ENDED_AT);
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.of(session));
        return session;
    }

    private static RiskSessionSnapshot snapshot(long owner, String state, LocalDateTime endedAt) {
        var snapshot = mock(RiskSessionSnapshot.class);
        when(snapshot.getUserId()).thenReturn(owner);
        when(snapshot.getId()).thenReturn(SESSION_ID);
        when(snapshot.getStartedAt()).thenReturn(STARTED_AT);
        when(snapshot.getEndedAt()).thenReturn(endedAt);
        when(snapshot.getStatus()).thenReturn(state);
        return snapshot;
    }

    private static RiskEvent event(RiskSessionSnapshot session, long id, String state) {
        var event = mock(RiskEvent.class);
        when(event.getId()).thenReturn(id);
        long userId = session.getUserId();
        UUID sessionId = session.getId();
        when(event.getUserId()).thenReturn(userId);
        when(event.getSessionId()).thenReturn(sessionId);
        when(event.getEventType()).thenReturn("SOUND");
        when(event.getDescription()).thenReturn("Test event");
        when(event.getStatus()).thenReturn(state);
        when(event.getDetectedAt()).thenReturn(STARTED_AT);
        when(event.getCreatedAt()).thenReturn(STARTED_AT);
        when(event.getUpdatedAt()).thenReturn(STARTED_AT);
        return event;
    }
}
