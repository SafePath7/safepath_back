package com.safepath.backend.risk;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.config.FirebaseConfig;
import com.safepath.backend.notification.NotificationService;
import com.safepath.backend.risk.dto.AdminRiskSessionSummaryResponse;
import com.safepath.backend.risk.dto.RiskEventDetailResponse;
import com.safepath.backend.risk.service.AdminRiskSessionHistoryService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "spring.sql.init.mode=never", "safepath.media.provider=local", "safepath.voice.audio.storage.enabled=false"})
@ActiveProfiles("admin-risk-history-db-test")
@EnabledIfEnvironmentVariable(named = "SAFEPATH_ADMIN_HISTORY_TEST_DB_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:(?!5433/)[0-9]{1,5}/safepath_admin_history_test")
@Transactional
class AdminRiskSessionHistoryIntegrationTest {
    private static final String DATABASE = "safepath_admin_history_test";
    private static final String ADMIN_UID = "admin-history-admin";
    private static final String MEMBER_UID = "admin-history-first";
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 29, 10, 0);
    private static final UUID TARGET = UUID.fromString("f0000000-0000-0000-0000-000000000001");
    private static final UUID SAME_START = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final UUID OTHER_SESSION = UUID.fromString("10000000-0000-0000-0000-000000000003");
    private static final UUID EMPTY_SESSION = UUID.fromString("10000000-0000-0000-0000-000000000004");
    private static final UUID MISSING = UUID.fromString("10000000-0000-0000-0000-000000000009");

    @Autowired JdbcTemplate jdbc;
    @Autowired AdminRiskSessionHistoryService history;
    @Autowired CurrentUser currentUser;
    @Autowired ObjectMapper json;
    @MockitoBean FirebaseConfig firebase;
    @MockitoBean FirebaseAdminRoleLookup roles;
    @MockitoBean NotificationService notifications;
    private long firstOwner;
    private long secondOwner;
    private long thirdOwner;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) {
        String url = required("SAFEPATH_ADMIN_HISTORY_TEST_DB_URL");
        String username = required("SAFEPATH_ADMIN_HISTORY_TEST_DB_USERNAME");
        String password = required("SAFEPATH_ADMIN_HISTORY_TEST_DB_PASSWORD");
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.hikari.jdbc-url", () -> url);
        properties.add("spring.datasource.username", () -> username);
        properties.add("spring.datasource.password", () -> password);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> username);
        properties.add("spring.flyway.password", () -> password);
    }

    private static String required(String name) {
        return Objects.requireNonNull(System.getenv(name), name + " must point to the dedicated database");
    }

    @BeforeEach
    void seedSessions() {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            assertThat(connection.getMetaData().getURL()).isEqualTo(required("SAFEPATH_ADMIN_HISTORY_TEST_DB_URL"));
            return null;
        });
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo(DATABASE);
        member(ADMIN_UID);
        firstOwner = member(MEMBER_UID);
        secondOwner = member("admin-history-second");
        thirdOwner = member("admin-history-third");
        when(roles.isAdmin(ADMIN_UID)).thenReturn(true);

        session(TARGET, firstOwner, START, "ACTIVE", null);
        session(SAME_START, secondOwner, START, "ENDED", START.plusMinutes(20));
        session(OTHER_SESSION, firstOwner, START.minusHours(1), "ACTIVE", null);
        session(EMPTY_SESSION, thirdOwner, START.minusHours(2), "ENDED", START.minusMinutes(90));
        session(UUID.randomUUID(), thirdOwner, START.plusHours(1), "ACTIVE", null);
        session(UUID.randomUUID(), secondOwner, START.minusHours(3), "ACTIVE", null);
        session(UUID.randomUUID(), firstOwner, START.minusHours(4), "ACTIVE", null);
    }

    @Test
    void validatesFlywayVersionsInDedicatedDatabase() {
        assertThat(jdbc.queryForList("""
                SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank
                """, String.class)).containsExactly("1", "2", "3", "4");
    }

    @Test
    void listsThreeOwnersInSqlOrderAcrossPagesWithoutExposingTotalCount() {
        var admin = actor(ADMIN_UID);
        var expected = jdbc.queryForList("SELECT id FROM safe_return_sessions ORDER BY started_at DESC, id DESC", UUID.class);
        assertThat(expected.subList(1, 3)).containsExactly(TARGET, SAME_START);

        var actual = new ArrayList<UUID>();
        var owners = new ArrayList<Long>();
        for (int page = 0; page < 4; page++) {
            var result = history.getAllSessions(admin, page, 3);
            var pageIds = result.items().stream().map(AdminRiskSessionSummaryResponse::sessionId).toList();
            int from = Math.min(page * 3, expected.size());
            int to = Math.min((page + 1) * 3, expected.size());
            assertThat(pageIds).containsExactlyElementsOf(expected.subList(from, to));
            assertThat(result.hasNext()).isEqualTo(page < 2);
            assertThat(json.valueToTree(result).has("totalCount")).isFalse();
            for (var item : result.items()) {
                assertThat(item.userId()).isEqualTo(jdbc.queryForObject(
                        "SELECT user_id FROM safe_return_sessions WHERE id = ?", Long.class, item.sessionId()));
                owners.add(item.userId());
            }
            if (page == 0) {
                assertThat(result.items().get(1).sessionStatus()).isEqualTo("ACTIVE");
                assertThat(result.items().get(1).endedAt()).isNull();
                assertThat(result.items().get(2).sessionStatus()).isEqualTo("ENDED");
                assertThat(result.items().get(2).endedAt()).isEqualTo(START.plusMinutes(20));
            }
            actual.addAll(pageIds);
        }
        assertThat(actual).hasSize(7).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
        assertThat(owners).containsOnly(firstOwner, secondOwner, thirdOwner);
    }

    @Test
    void pagesFortyOneEventsOfAnotherOwnerInExactSqlOrder() {
        var admin = actor(ADMIN_UID);
        assertThat(admin.id()).isNotEqualTo(firstOwner);
        var statuses = List.of("PENDING", "CONFIRMED", "DISMISSED");
        for (int index = 0; index < 41; index++) {
            event(TARGET, statuses.get(index % 3), START.plusMinutes((index / 3) % 3));
        }
        event(OTHER_SESSION, "PENDING", START.plusHours(1));
        event(SAME_START, "CONFIRMED", START.plusHours(2));
        var expected = jdbc.queryForList("""
                SELECT id FROM risk_events WHERE session_id = ? ORDER BY detected_at DESC, id DESC
                """, Long.class, TARGET);
        var actual = new ArrayList<Long>();
        var actualStatuses = new ArrayList<String>();

        for (int page = 0; page < 4; page++) {
            var result = history.getAdminSessionDetail(admin, TARGET, page, 20);
            assertThat(result.sessionId()).isEqualTo(TARGET);
            assertThat(result.userId()).isEqualTo(firstOwner);
            assertThat(result.startedAt()).isEqualTo(START);
            assertThat(result.endedAt()).isNull();
            assertThat(result.sessionStatus()).isEqualTo("ACTIVE");
            assertThat(result.events().hasNext()).isEqualTo(page < 2);
            var rows = result.events().items();
            int from = Math.min(page * 20, expected.size());
            int to = Math.min((page + 1) * 20, expected.size());
            assertThat(rows).extracting(RiskEventDetailResponse::id).containsExactlyElementsOf(expected.subList(from, to));
            assertThat(rows).allSatisfy(event -> {
                assertThat(event.userId()).isEqualTo(firstOwner);
                assertThat(event.sessionId()).isEqualTo(TARGET);
                assertThat(event.eventType()).isEqualTo("SOUND");
                assertThat(event.description()).isEqualTo("Admin history fixture");
                assertThat(event.detectedAt()).isBetween(START.toInstant(ZoneOffset.UTC),
                        START.plusMinutes(2).toInstant(ZoneOffset.UTC));
                assertThat(event.createdAt()).isEqualTo(START.toInstant(ZoneOffset.UTC));
                assertThat(event.updatedAt()).isEqualTo(START.toInstant(ZoneOffset.UTC));
            });
            actual.addAll(rows.stream().map(RiskEventDetailResponse::id).toList());
            actualStatuses.addAll(rows.stream().map(RiskEventDetailResponse::status).toList());
        }

        assertThat(actual).hasSize(41).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
        assertThat(actualStatuses).containsOnlyElementsOf(statuses);
    }

    @Test
    void returnsEndedSessionWithEmptyEvents() {
        var result = history.getAdminSessionDetail(actor(ADMIN_UID), EMPTY_SESSION, 0, 20);
        assertThat(result.userId()).isEqualTo(thirdOwner);
        assertThat(result.sessionStatus()).isEqualTo("ENDED");
        assertThat(result.endedAt()).isEqualTo(START.minusMinutes(90));
        assertThat(result.events().items()).isEmpty();
        assertThat(result.events().hasNext()).isFalse();
    }

    @Test
    void deniesMemberOnListAndDetailIncludingOwnSession() {
        var member = actor(MEMBER_UID);
        assertError(() -> history.getAllSessions(member, 0, 20), HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertError(() -> history.getAdminSessionDetail(member, TARGET, 0, 20), HttpStatus.FORBIDDEN, "FORBIDDEN");
    }

    @Test
    void propagatesRoleLookupOutageOnBothRoutes() {
        when(roles.isAdmin(ADMIN_UID)).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "ADMIN_ROLE_LOOKUP_UNAVAILABLE", "Test role lookup outage"));
        var admin = actor(ADMIN_UID);
        assertError(() -> history.getAllSessions(admin, 0, 20), HttpStatus.SERVICE_UNAVAILABLE,
                "ADMIN_ROLE_LOOKUP_UNAVAILABLE");
        assertError(() -> history.getAdminSessionDetail(admin, TARGET, 0, 20), HttpStatus.SERVICE_UNAVAILABLE,
                "ADMIN_ROLE_LOOKUP_UNAVAILABLE");
    }

    @Test
    void rejectsMissingSessionAndInvalidPageArguments() {
        var admin = actor(ADMIN_UID);
        assertError(() -> history.getAdminSessionDetail(admin, MISSING, 0, 20), HttpStatus.NOT_FOUND, "NOT_FOUND");
        for (var invalid : Map.of(-1, 20, 0, 101, Integer.MAX_VALUE, 20).entrySet()) {
            int page = invalid.getKey();
            int size = invalid.getValue();
            assertError(() -> history.getAllSessions(admin, page, size), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
            assertError(() -> history.getAdminSessionDetail(admin, TARGET, page, size),
                    HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
    }

    private Actor actor(String uid) {
        return currentUser.resolve(UsernamePasswordAuthenticationToken.authenticated(uid, null, List.of()));
    }

    private static void assertError(Runnable call, HttpStatus status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ApiException.class, error -> {
            assertThat(error.status()).isEqualTo(status);
            assertThat(error.code()).isEqualTo(code);
        });
    }

    private long member(String uid) {
        return Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO users (firebase_uid, name, email, phone_hash, phone_encrypted)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, Long.class, uid, uid, uid + "@example.invalid", uid, "fixture"));
    }

    private void session(UUID id, long owner, LocalDateTime startedAt, String state, LocalDateTime endedAt) {
        jdbc.update("""
                INSERT INTO safe_return_sessions (id, user_id, status, started_at, ended_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, owner, state, Timestamp.valueOf(startedAt), endedAt == null ? null : Timestamp.valueOf(endedAt));
    }

    private void event(UUID sessionId, String status, LocalDateTime detectedAt) {
        jdbc.update("""
                INSERT INTO risk_events (session_id, event_type, description, status, detected_at, created_at, updated_at)
                VALUES (?, 'SOUND', 'Admin history fixture', ?, ?, ?, ?)
                """, sessionId, status, Timestamp.valueOf(detectedAt), Timestamp.valueOf(START), Timestamp.valueOf(START));
    }
}
