package com.safepath.backend.risk;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.config.FirebaseConfig;
import com.safepath.backend.notification.NotificationService;
import com.safepath.backend.risk.dto.RiskEventDetailResponse;
import com.safepath.backend.risk.dto.RiskSessionSummaryResponse;
import com.safepath.backend.risk.service.RiskSessionHistoryService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "spring.sql.init.mode=never", "safepath.media.provider=local", "safepath.voice.audio.storage.enabled=false"})
@ActiveProfiles("risk-history-db-test")
@EnabledIfEnvironmentVariable(named = "SAFEPATH_HISTORY_TEST_DB_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:(?!5433/)[0-9]{1,5}/safepath_history_test")
@Transactional
class RiskSessionHistoryIntegrationTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 29, 10, 0);
    private static final UUID OLDER = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID TIED_LOW = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final UUID TIED_HIGH = UUID.fromString("f0000000-0000-0000-0000-000000000003");
    private static final UUID FOREIGN = UUID.fromString("10000000-0000-0000-0000-000000000004");
    private static final UUID MISSING = UUID.fromString("10000000-0000-0000-0000-000000000005");

    @Autowired JdbcTemplate jdbc;
    @Autowired RiskSessionHistoryService history;
    @MockitoBean FirebaseConfig firebase;
    @MockitoBean NotificationService notifications;
    private long owner;
    private long other;
    private long empty;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) {
        String url = required("SAFEPATH_HISTORY_TEST_DB_URL");
        String username = required("SAFEPATH_HISTORY_TEST_DB_USERNAME");
        String password = required("SAFEPATH_HISTORY_TEST_DB_PASSWORD");
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.hikari.jdbc-url", () -> url);
        properties.add("spring.datasource.username", () -> username);
        properties.add("spring.datasource.password", () -> password);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> username);
        properties.add("spring.flyway.password", () -> password);
    }

    private static String required(String name) {
        return Objects.requireNonNull(System.getenv(name), name + " must point to the dedicated test environment");
    }

    @BeforeEach
    void seedOwnedAndForeignSessions() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("safepath_history_test");
        owner = member("owner");
        other = member("other");
        empty = member("empty");
        session(OLDER, owner, START.minusHours(1), "ENDED", START.minusMinutes(30));
        session(TIED_LOW, owner, START, "ENDED", START.plusMinutes(15));
        session(TIED_HIGH, owner, START, "ACTIVE", null);
        session(FOREIGN, other, START.plusMinutes(5), "ACTIVE", null);
    }

    @Test
    void validatesSchemaAndFlywayThroughV4() {
        assertThat(jdbc.queryForList("""
                SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL
                ORDER BY installed_rank
                """, String.class)).containsExactly("1", "2", "3", "4");
    }

    @Test
    void pagesOnlyOwnedSessionsWithPostgresUuidTieBreak() {
        var first = history.getMySessionHistory(owner, 0, 2);
        var second = history.getMySessionHistory(owner, 1, 2);
        var pastEnd = history.getMySessionHistory(owner, 2, 2);

        assertThat(first.items()).extracting(RiskSessionSummaryResponse::sessionId)
                .containsExactly(TIED_HIGH, TIED_LOW);
        assertThat(first.items()).extracting(RiskSessionSummaryResponse::sessionStatus).containsExactly("ACTIVE", "ENDED");
        assertThat(first.items().getFirst().endedAt()).isNull();
        assertThat(first.items().getLast().endedAt()).isEqualTo(START.plusMinutes(15));
        assertThat(first.hasNext()).isTrue();
        assertThat(second.items()).extracting(RiskSessionSummaryResponse::sessionId).containsExactly(OLDER);
        assertThat(second.hasNext()).isFalse();
        assertThat(pastEnd.items()).isEmpty();
        assertThat(pastEnd.hasNext()).isFalse();
        assertThat(history.getMySessionHistory(other, 0, 2).items())
                .extracting(RiskSessionSummaryResponse::sessionId).containsExactly(FOREIGN);
    }

    @Test
    void returnsEmptyPageForMemberWithoutHistory() {
        var page = history.getMySessionHistory(empty, 0, 20);
        assertThat(page.items()).isEmpty();
        assertThat(page.hasNext()).isFalse();
    }

    @Test
    void readsFortyOneEventsAcrossThreePagesInExactDatabaseOrder() {
        var statuses = List.of("PENDING", "CONFIRMED", "DISMISSED");
        for (int index = 0; index < 41; index++) {
            event(TIED_HIGH, statuses.get(index % statuses.size()), START.plusMinutes((index / 3) % 3));
        }
        event(TIED_LOW, "PENDING", START.plusHours(1));
        event(FOREIGN, "CONFIRMED", START.plusHours(2));
        var expectedIds = jdbc.queryForList("""
                SELECT id FROM risk_events WHERE session_id = ? ORDER BY detected_at DESC, id DESC
                """, Long.class, TIED_HIGH);

        var actualIds = new ArrayList<Long>();
        for (int page = 0; page < 3; page++) {
            var detail = history.getSessionDetail(owner, TIED_HIGH, page, 20);
            assertThat(detail.sessionId()).isEqualTo(TIED_HIGH);
            assertThat(detail.startedAt()).isEqualTo(START);
            assertThat(detail.endedAt()).isNull();
            assertThat(detail.sessionStatus()).isEqualTo("ACTIVE");
            assertThat(detail.events().hasNext()).isEqualTo(page < 2);
            assertThat(detail.events().items()).extracting(RiskEventDetailResponse::id)
                    .containsExactlyElementsOf(expectedIds.subList(page * 20, Math.min((page + 1) * 20, 41)));
            assertThat(detail.events().items()).allSatisfy(event -> {
                assertThat(event.userId()).isEqualTo(owner);
                assertThat(event.sessionId()).isEqualTo(TIED_HIGH);
                assertThat(event.eventType()).isEqualTo("SOUND");
                assertThat(event.description()).isEqualTo("History integration fixture");
                assertThat(statuses).contains(event.status());
                assertThat(event.detectedAt()).isBetween(START.toInstant(ZoneOffset.UTC),
                        START.plusMinutes(2).toInstant(ZoneOffset.UTC));
                assertThat(event.createdAt()).isEqualTo(START.toInstant(ZoneOffset.UTC));
                assertThat(event.updatedAt()).isEqualTo(START.toInstant(ZoneOffset.UTC));
            });
            if (page == 0) {
                assertThat(detail.events().items()).extracting(RiskEventDetailResponse::status)
                        .contains("PENDING", "CONFIRMED", "DISMISSED");
            }
            actualIds.addAll(detail.events().items().stream().map(RiskEventDetailResponse::id).toList());
        }
        assertThat(actualIds).hasSize(41).doesNotHaveDuplicates().containsExactlyElementsOf(expectedIds);
    }

    @Test
    void rejectsForeignAndMissingSessionsWithSameExceptionContract() {
        for (UUID id : List.of(FOREIGN, MISSING)) {
            assertThatThrownBy(() -> history.getSessionDetail(owner, id, 0, 20))
                    .isInstanceOfSatisfying(ApiException.class, error -> {
                        assertThat(error.status()).isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(error.code()).isEqualTo("NOT_FOUND");
                    });
        }
    }

    @Test
    void returnsOwnedEndedSessionWithEmptyEvents() {
        var detail = history.getSessionDetail(owner, OLDER, 0, 20);
        assertThat(detail.sessionStatus()).isEqualTo("ENDED");
        assertThat(detail.endedAt()).isEqualTo(START.minusMinutes(30));
        assertThat(detail.events().items()).isEmpty();
        assertThat(detail.events().hasNext()).isFalse();
    }

    private long member(String name) {
        return Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO users (firebase_uid, name, email, phone_hash, phone_encrypted)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, Long.class, "history-" + name, name, name + "@example.invalid", "history-" + name, "fixture"));
    }

    private void session(UUID id, long userId, LocalDateTime startedAt, String status, LocalDateTime endedAt) {
        jdbc.update("""
                INSERT INTO safe_return_sessions (id, user_id, status, started_at, ended_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, userId, status, Timestamp.valueOf(startedAt),
                endedAt == null ? null : Timestamp.valueOf(endedAt));
    }

    private void event(UUID sessionId, String status, LocalDateTime detectedAt) {
        jdbc.update("""
                INSERT INTO risk_events (session_id, event_type, description, status, detected_at, created_at, updated_at)
                VALUES (?, 'SOUND', 'History integration fixture', ?, ?, ?, ?)
                """, sessionId, status, Timestamp.valueOf(detectedAt), Timestamp.valueOf(START), Timestamp.valueOf(START));
    }
}
