package com.safepath.backend.notification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.config.FirebaseConfig;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.model.SafetyStatus;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.session.store.SelectedGuardianStore;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Risk and SOS alerts go only to the guardians chosen when the session started. Real PostgreSQL
 * (temp tables, rolled back) checks that each of them must still be an accepted guardian.
 * Same test setup as the guardian API tests, so they share one application context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Transactional
class SelectedGuardianAlertTests {
    @Autowired NotificationService notifications;
    @Autowired ActiveSessionStore sessions;
    @Autowired SelectedGuardianStore selected;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean FirebaseConfig firebaseConfig;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;

    final List<String> sentTo = new ArrayList<>();
    final List<UUID> started = new ArrayList<>();
    MockedStatic<FirebaseMessaging> firebase;
    long user;
    long chosen;
    long notChosen;

    @BeforeEach
    void setup() throws Exception {
        for (String table : new String[] {"users", "guardian_registrations"}) {
            jdbc.execute("CREATE TEMP TABLE " + table + " (LIKE public." + table + " INCLUDING ALL) ON COMMIT DROP");
        }
        user = member("user", null);
        chosen = guardian("chosen", "ACCEPTED");
        notChosen = guardian("not-chosen", "ACCEPTED");

        FirebaseMessaging messaging = mock(FirebaseMessaging.class);
        when(messaging.sendEach(anyList())).thenAnswer(call -> {
            List<Message> messages = call.getArgument(0);
            messages.forEach(message -> sentTo.add((String) ReflectionTestUtils.getField(message, "token")));
            BatchResponse response = mock(BatchResponse.class);
            when(response.getSuccessCount()).thenReturn(messages.size());
            return response;
        });
        firebase = mockStatic(FirebaseMessaging.class);
        firebase.when(FirebaseMessaging::getInstance).thenReturn(messaging);
    }

    @AfterEach
    void cleanup() {
        firebase.close();
        started.forEach(id -> {
            selected.remove(id);
            sessions.remove(id);
        });
    }

    @Test
    void aRiskAlertReachesOnlyTheChosenGuardiansWhoAreStillAccepted() {
        long pending = guardian("pending", "PENDING");
        long suspended = guardian("suspended", "SUSPENDED");
        long noToken = member("no-token", null);
        jdbc.update("INSERT INTO guardian_registrations (user_id,guardian_id,status) VALUES (?,?,'ACCEPTED')",
                user, noToken);
        long stranger = member("stranger", "stranger-token");
        UUID session = start(user, chosen, pending, suspended, noToken, stranger);

        var result = notifications.notifyRiskEventUpdate(user, session, "scream");

        assertThat(sentTo).containsExactly("chosen-token");
        assertThat(result).isEqualTo(new NotificationService.NotificationResult(1, 0));
    }

    @Test
    void aRiskAlertForAnEndedUnknownOrAnotherMembersSessionReachesNobody() {
        UUID ended = start(user, chosen);
        selected.remove(ended);
        sessions.remove(ended);
        UUID others = start(notChosen, chosen);

        for (UUID session : new UUID[] {ended, UUID.randomUUID(), others}) {
            assertThat(notifications.notifyRiskEventUpdate(user, session, "scream"))
                    .isEqualTo(new NotificationService.NotificationResult(0, 0));
        }
        assertThat(sentTo).isEmpty();
    }

    @Test
    void sosReachesOnlyTheChosenGuardiansOfTheRunningSession() throws Exception {
        UUID session = start(user, chosen);

        var result = notifications.sendSosToGuardians("user").orElseThrow();

        assertThat(sentTo).containsExactly("chosen-token");
        assertThat(result).isEqualTo(new NotificationService.SosAlertResult(1, 0));
        assertThat(sessions.findById(session).orElseThrow().safetyStatus()).isEqualTo(SafetyStatus.EMERGENCY);
    }

    @Test
    void sosWithoutARunningSessionReachesNobody() throws Exception {
        assertThat(notifications.sendSosToGuardians("user").orElseThrow())
                .isEqualTo(new NotificationService.SosAlertResult(0, 0));
        assertThat(sentTo).isEmpty();
    }

    private UUID start(long owner, long... guardians) {
        UUID id = UUID.randomUUID();
        sessions.saveSession(new ActiveSession(id, owner, Instant.now()));
        started.add(id);
        selected.save(id, java.util.Arrays.stream(guardians).boxed().collect(java.util.stream.Collectors.toSet()));
        return id;
    }

    private long guardian(String uid, String status) {
        long id = member(uid, uid + "-token");
        jdbc.update("INSERT INTO guardian_registrations (user_id,guardian_id,status) VALUES (?,?,?)", user, id, status);
        return id;
    }

    private long member(String uid, String fcmToken) {
        return jdbc.queryForObject("INSERT INTO users (firebase_uid,name,phone_hash,phone_encrypted,email,fcm_token) "
                + "VALUES (?,?,?,'test',?,?) RETURNING id", Long.class, uid, uid, uid, uid + "@example.test", fcmToken);
    }
}
