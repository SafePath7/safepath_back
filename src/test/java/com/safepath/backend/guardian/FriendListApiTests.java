package com.safepath.backend.guardian;

import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.config.FirebaseConfig;
import com.safepath.backend.guardian.entity.PermissionType;
import com.safepath.backend.guardian.service.GuardianRegistrationService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real PostgreSQL/HTTP mappings with only the Firebase calls replaced. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Transactional
class FriendListApiTests {
    private static final String URL = "/api/friends";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired GuardianRegistrationService registrations;
    @MockitoBean FirebaseConfig firebaseConfig;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;
    long me;

    @BeforeEach
    void setup() {
        for (String table : new String[] {"users", "guardian_registrations"}) {
            jdbc.execute("CREATE TEMP TABLE " + table + " (LIKE public." + table + " INCLUDING ALL) ON COMMIT DROP");
        }
        me = member("me", "나");
        when(tokens.verifyIdToken(anyString())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void acceptedFriendsComeWithMemberIdAndProfileNameNewestFirst() throws Exception {
        long older = member("older", "김친구");
        long newer = member("newer", "이친구");
        registration(me, older, "ACCEPTED", 1);
        registration(me, newer, "ACCEPTED", 1);

        mvc.perform(get(URL).header("Authorization", "Bearer me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].memberId").value(newer))
                .andExpect(jsonPath("$[0].name").value("이친구"))
                .andExpect(jsonPath("$[1].memberId").value(older))
                .andExpect(jsonPath("$[1].name").value("김친구"));
    }

    @Test
    void onlyFriendsTheSessionStartAcceptsAreListed() throws Exception {
        long friend = member("friend", "수락");
        registration(me, friend, "ACCEPTED", 1);
        for (String status : new String[] {"PENDING", "REJECTED", "REVOKED", "SUSPENDED"}) {
            registration(me, member(status, status), status, 1);
        }
        registration(me, member("noLocation", "위치끔"), "ACCEPTED", 0);
        // One direction: someone who asked me is not my friend for my own safe return.
        registration(member("asker", "요청자"), me, "ACCEPTED", 1);

        mvc.perform(get(URL).header("Authorization", "Bearer me"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].memberId").value(friend));
        // The same rule SafeReturnSessionService.validateForStart applies to each selected ID.
        assertThat(registrations.hasGuardianPermission(me, friend, PermissionType.LOCATION)).isTrue();
    }

    @Test
    void callerIsTakenFromTheTokenNotTheRequest() throws Exception {
        long other = member("other", "다른사람");
        registration(other, member("hisFriend", "남의친구"), "ACCEPTED", 1);

        mvc.perform(get(URL).param("userId", String.valueOf(other)).header("Authorization", "Bearer me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void missingTokenOrUnknownMemberIsRejected() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).header("Authorization", "Bearer notRegistered")).andExpect(status().is4xxClientError());
    }

    private long member(String uid, String name) {
        return jdbc.queryForObject("INSERT INTO users (firebase_uid,name,phone_hash,phone_encrypted,email) VALUES (?,?,?,'test',?) RETURNING id",
                Long.class, uid, name, uid, uid + "@example.test");
    }

    private void registration(long userId, long guardianId, String status, int location) {
        jdbc.update("INSERT INTO guardian_registrations (user_id,guardian_id,status,can_view_location) VALUES (?,?,?,?)",
                userId, guardianId, status, location);
    }
}
