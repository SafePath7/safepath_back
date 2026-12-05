package com.safepath.backend.guardian;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.config.FirebaseConfig;
import com.safepath.backend.guardian.event.GuardianAccessChangedEvent;
import com.safepath.backend.guardian.event.GuardianAccessChangedEvent.Reason;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL, HTTP and Spring transaction events with only Firebase replaced. Each test ends
 * its transaction itself: a commit drops the temp tables, so no public row is ever written.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Transactional
class GuardianAccessChangedEventTests {
    private static final String URL = "/api/guardian-registrations/";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired Listener listener;
    @MockitoBean FirebaseConfig firebaseConfig;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;
    long user;
    long guardian;

    @TestConfiguration
    static class Listener {
        final List<GuardianAccessChangedEvent> events = new CopyOnWriteArrayList<>();

        @TransactionalEventListener
        void on(GuardianAccessChangedEvent event) {
            events.add(event);
        }
    }

    @BeforeEach
    void setup() {
        listener.events.clear();
        for (String table : new String[] {"users", "guardian_registrations"}) {
            jdbc.execute("CREATE TEMP TABLE " + table + " (LIKE public." + table + " INCLUDING ALL) ON COMMIT DROP");
        }
        user = member("user");
        guardian = member("guardian");
        member("admin");
        when(tokens.verifyIdToken(anyString())).thenAnswer(call -> call.getArgument(0));
        when(roles.isAdmin("admin")).thenReturn(true);
    }

    @Test
    void revokeReachesListenersOnlyAfterCommit() throws Exception {
        long id = registration("ACCEPTED", 1);

        mvc.perform(patch(URL + id + "/revoke").header("Authorization", "Bearer user")).andExpect(status().isOk());
        assertThat(listener.events).isEmpty();

        commit();
        assertThat(listener.events).containsExactly(new GuardianAccessChangedEvent(user, guardian, Reason.REVOKED));
    }

    @Test
    void revokingAFriendDeletesBothDirectionsAndPublishesBoth() throws Exception {
        registration("ACCEPTED", 1);
        long reverse = reverse("ACCEPTED", 1);

        // Either member may end the friendship, from either direction's registration.
        mvc.perform(patch(URL + reverse + "/revoke").header("Authorization", "Bearer user")).andExpect(status().isOk());
        assertThat(statuses()).isEmpty();

        commit();
        assertThat(listener.events).containsExactlyInAnyOrder(
                new GuardianAccessChangedEvent(user, guardian, Reason.REVOKED),
                new GuardianAccessChangedEvent(guardian, user, Reason.REVOKED));
    }

    @Test
    void revokeLeavesAnEndedOrSuspendedOtherDirectionAlone() throws Exception {
        long id = registration("ACCEPTED", 1);
        reverse("SUSPENDED", 1);
        mvc.perform(patch(URL + id + "/revoke").header("Authorization", "Bearer guardian")).andExpect(status().isOk());

        long other = member("other");
        long withOther = registration(other, "ACCEPTED", 1);
        jdbc.update("INSERT INTO guardian_registrations (user_id,guardian_id,status) VALUES (?,?,'REJECTED')",
                other, user);
        mvc.perform(patch(URL + withOther + "/revoke").header("Authorization", "Bearer user"))
                .andExpect(status().isOk());

        assertThat(statuses()).containsExactlyInAnyOrder("SUSPENDED", "REJECTED");
        assertThat(jdbc.queryForObject("SELECT status FROM guardian_registrations WHERE user_id = ? AND guardian_id = ?",
                String.class, guardian, user)).isEqualTo("SUSPENDED");
        assertThat(jdbc.queryForObject("SELECT status FROM guardian_registrations WHERE user_id = ? AND guardian_id = ?",
                String.class, other, user)).isEqualTo("REJECTED");
        commit();
        assertThat(listener.events).containsExactlyInAnyOrder(
                new GuardianAccessChangedEvent(user, guardian, Reason.REVOKED),
                new GuardianAccessChangedEvent(user, other, Reason.REVOKED));
    }

    @Test
    void suspendByAdminIsPublished() throws Exception {
        long id = registration("ACCEPTED", 1);

        mvc.perform(patch(URL + id + "/suspend").header("Authorization", "Bearer admin")).andExpect(status().isOk());

        commit();
        assertThat(listener.events).containsExactly(new GuardianAccessChangedEvent(user, guardian, Reason.SUSPENDED));
    }

    @Test
    void turningLocationOffIsPublished() throws Exception {
        long id = registration("ACCEPTED", 1);

        permissions(id, false);

        commit();
        assertThat(listener.events).containsExactly(
                new GuardianAccessChangedEvent(user, guardian, Reason.LOCATION_REMOVED));
    }

    @Test
    void rolledBackRevokeIsNeverHandled() throws Exception {
        long id = registration("ACCEPTED", 1);

        mvc.perform(patch(URL + id + "/revoke").header("Authorization", "Bearer user")).andExpect(status().isOk());

        TestTransaction.flagForRollback();
        TestTransaction.end();
        assertThat(listener.events).isEmpty();
    }

    @Test
    void changesThatDoNotRemoveLocationAreNotPublished() throws Exception {
        long keepsLocation = registration("ACCEPTED", 1);
        permissions(keepsLocation, true);
        long pending = registration(member("other"), "PENDING", 0);
        mvc.perform(patch(URL + pending + "/revoke").header("Authorization", "Bearer user")).andExpect(status().isOk());
        long noLocation = registration(member("third"), "ACCEPTED", 0);
        mvc.perform(patch(URL + noLocation + "/suspend").header("Authorization", "Bearer admin"))
                .andExpect(status().isOk());

        commit();
        assertThat(listener.events).isEmpty();
    }

    private void permissions(long id, boolean location) throws Exception {
        mvc.perform(patch(URL + id + "/permissions").header("Authorization", "Bearer user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"canViewLocation\":" + location
                                + ",\"canViewStatus\":true,\"canViewPersonalInfo\":false}"))
                .andExpect(status().isOk());
    }

    private void commit() {
        TestTransaction.flagForCommit();
        TestTransaction.end();
    }

    private long member(String uid) {
        return jdbc.queryForObject("INSERT INTO users (firebase_uid,name,phone_hash,phone_encrypted,email) VALUES (?,?,?,'test',?) RETURNING id",
                Long.class, uid, uid, uid, uid + "@example.test");
    }

    private long reverse(String status, int location) {
        return jdbc.queryForObject("INSERT INTO guardian_registrations (user_id,guardian_id,status,can_view_location) "
                + "VALUES (?,?,?,?) RETURNING id", Long.class, guardian, user, status, location);
    }

    private List<String> statuses() {
        return jdbc.queryForList("SELECT status FROM guardian_registrations", String.class);
    }

    private long registration(String status, int location) {
        return registration(guardian, status, location);
    }

    private long registration(long guardianId, String status, int location) {
        return jdbc.queryForObject("INSERT INTO guardian_registrations (user_id,guardian_id,status,can_view_location) "
                + "VALUES (?,?,?,?) RETURNING id", Long.class, user, guardianId, status, location);
    }
}
