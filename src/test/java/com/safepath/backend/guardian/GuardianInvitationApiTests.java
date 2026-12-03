package com.safepath.backend.guardian;

import java.time.Duration;
import java.time.Instant;

import com.jayway.jsonpath.JsonPath;
import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.config.FirebaseConfig;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real PostgreSQL/HTTP mappings with only the Firebase calls replaced. */
@SpringBootTest(properties = "safepath.guardian.invitation.secret=invitation-test-secret")
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Transactional
class GuardianInvitationApiTests {
    private static final String URL = "/api/guardian-invitations";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean FirebaseConfig firebaseConfig;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;
    long inviter;
    long guardian;

    @BeforeEach
    void setup() {
        for (String table : new String[] {"users", "guardian_registrations"}) {
            jdbc.execute("CREATE TEMP TABLE " + table + " (LIKE public." + table + " INCLUDING ALL) ON COMMIT DROP");
        }
        inviter = member("inviter", "초대한사람");
        guardian = member("guardian", "엄마");
        when(tokens.verifyIdToken(anyString())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void acceptingTheLinkMakesTheCallerAnAcceptedGuardianAndFriendAtOnce() throws Exception {
        Instant before = Instant.now();
        String body = mvc.perform(post(URL).header("Authorization", "Bearer inviter"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        Instant expiresAt = Instant.parse(JsonPath.read(body, "$.expiresAt"));
        assertThat(expiresAt).isBetween(before.plus(Duration.ofHours(24)), Instant.now().plus(Duration.ofHours(24)).plusMillis(1));

        accept("guardian", JsonPath.read(body, "$.code"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(inviter))
                .andExpect(jsonPath("$.guardianId").value(guardian))
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.canViewLocation").value(true));

        mvc.perform(get("/api/friends").header("Authorization", "Bearer inviter"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].memberId").value(guardian))
                .andExpect(jsonPath("$[0].name").value("엄마"));
        // One direction: the guardian does not get the inviter as a friend.
        mvc.perform(get("/api/friends").header("Authorization", "Bearer guardian"))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void theSameLinkCanBeOpenedAgainAndSharedUntilItExpires() throws Exception {
        String code = issue();
        accept("guardian", code).andExpect(status().isOk());
        accept("guardian", code).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
        long father = member("father", "아빠");
        accept("father", code).andExpect(status().isOk()).andExpect(jsonPath("$.guardianId").value(father));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM guardian_registrations WHERE user_id = ?",
                Integer.class, inviter)).isEqualTo(2);
    }

    @Test
    void aPendingRequestIsAcceptedButAnAdminSuspensionStays() throws Exception {
        registration(inviter, guardian, "PENDING");
        accept("guardian", issue()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));

        long suspended = member("suspended", "중지됨");
        registration(inviter, suspended, "SUSPENDED");
        accept("suspended", issue()).andExpect(status().isConflict());
        assertThat(statusOf(inviter, suspended)).isEqualTo("SUSPENDED");
    }

    @Test
    void anOldLinkCannotUndoARevokeButANewOneReconnects() throws Exception {
        String old = issue();
        long id = JsonPath.<Integer>read(accept("guardian", old).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(patch("/api/guardian-registrations/" + id + "/revoke").header("Authorization", "Bearer inviter"))
                .andExpect(status().isOk());

        accept("guardian", old).andExpect(status().isConflict());
        assertThat(statusOf(inviter, guardian)).isEqualTo("REVOKED");

        accept("guardian", issue()).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.canViewLocation").value(true));
    }

    @Test
    void ownForgedOrUnauthenticatedAcceptsAreRejected() throws Exception {
        String code = issue();
        accept("inviter", code).andExpect(status().isBadRequest());
        String[] parts = code.split("\\.");
        accept("guardian", guardian + "." + parts[1] + "." + parts[2]).andExpect(status().isBadRequest());
        accept("guardian", "").andExpect(status().isBadRequest());
        mvc.perform(post(URL + "/accept").contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(URL)).andExpect(status().isUnauthorized());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM guardian_registrations", Integer.class)).isZero();
    }

    @Test
    void anInviterWhoLeftCannotBeJoined() throws Exception {
        String code = issue();
        jdbc.update("DELETE FROM users WHERE id = ?", inviter);

        accept("guardian", code).andExpect(status().isNotFound());
    }

    private String issue() throws Exception {
        return JsonPath.read(mvc.perform(post(URL).header("Authorization", "Bearer inviter"))
                .andReturn().getResponse().getContentAsString(), "$.code");
    }

    private ResultActions accept(String uid, String code) throws Exception {
        return mvc.perform(post(URL + "/accept").header("Authorization", "Bearer " + uid)
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"));
    }

    private String statusOf(long userId, long guardianId) {
        return jdbc.queryForObject("SELECT status FROM guardian_registrations WHERE user_id = ? AND guardian_id = ?",
                String.class, userId, guardianId);
    }

    private long member(String uid, String name) {
        return jdbc.queryForObject("INSERT INTO users (firebase_uid,name,phone_hash,phone_encrypted,email) VALUES (?,?,?,'test',?) RETURNING id",
                Long.class, uid, name, uid, uid + "@example.test");
    }

    private void registration(long userId, long guardianId, String status) {
        jdbc.update("INSERT INTO guardian_registrations (user_id,guardian_id,status) VALUES (?,?,?)",
                userId, guardianId, status);
    }
}
