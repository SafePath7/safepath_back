package com.safepath.backend.risk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.safepath.backend.auth.FirebaseTokenService;
import com.safepath.backend.common.auth.CurrentUser;
import com.safepath.backend.common.auth.CurrentUser.Actor;
import com.safepath.backend.common.auth.FirebaseAdminRoleLookup;
import com.safepath.backend.common.exception.ApiException;
import com.safepath.backend.config.FirebaseConfig;
import com.safepath.backend.notification.NotificationService;
import com.safepath.backend.risk.dto.EventRequest;
import com.safepath.backend.risk.repository.RiskEventRepository;
import com.safepath.backend.risk.service.AdminRiskSessionDeletionService;
import com.safepath.backend.risk.service.AdminRiskSessionHistoryService;
import com.safepath.backend.risk.service.EventMediaRetentionService;
import com.safepath.backend.risk.service.RiskService;
import com.safepath.backend.risk.service.RiskSessionBridge;
import com.safepath.backend.risk.service.RiskSessionHistoryService;
import com.safepath.backend.risk.storage.LocalEventMediaStorage;
import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.service.SafeReturnSessionService;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.user.service.UserOperations;
import com.safepath.backend.session.store.SessionChannelStore;
import com.safepath.backend.websocket.InMemoryChannelRegistry;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "spring.sql.init.mode=never", "safepath.media.provider=local", "safepath.media.retention.enabled=false",
        "safepath.voice.audio.storage.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("admin-risk-deletion-db-test")
@EnabledIfEnvironmentVariable(named = "SAFEPATH_ADMIN_DELETION_TEST_DB_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:(?!5433/)[0-9]{1,5}/safepath_admin_deletion_test")
@Timeout(40)
class AdminRiskSessionDeletionIntegrationTest {
    private static final String DATABASE = "safepath_admin_deletion_test";
    private static final String OWNER_UID = "deletion-owner";
    private static final Actor ADMIN = new Actor(90L, true);
    private static final byte[] CONTENT = {11, 23, 37};
    private static final int WAIT_SECONDS = 12;

    @TempDir static Path mediaRoot;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AdminRiskSessionDeletionService deletion;
    @Autowired AdminRiskSessionHistoryService adminHistory;
    @Autowired RiskSessionHistoryService userHistory;
    @Autowired EventMediaRetentionService retention;
    @Autowired RiskService risks;
    @Autowired SafeReturnSessionService safeReturn;
    @Autowired UserOperations users;
    @Autowired ActiveSessionStore activeSessions;
    @Autowired CurrentUser currentUser;
    @Autowired EntityManager entityManager;
    @Autowired SessionChannelStore sessionChannels;
    @Autowired InMemoryChannelRegistry channels;
    @MockitoBean FirebaseConfig firebase;
    @MockitoBean FirebaseTokenService tokens;
    @MockitoBean FirebaseAdminRoleLookup roles;
    @MockitoBean NotificationService notifications;
    @MockitoSpyBean LocalEventMediaStorage storage;
    @MockitoSpyBean RiskSessionBridge bridge;
    @MockitoSpyBean RiskEventRepository events;
    private long owner;
    private long otherOwner;
    private long adminId;
    private UUID target;
    private ExecutorService threads;

    @DynamicPropertySource
    static void isolatedResources(DynamicPropertyRegistry properties) {
        String url = env("URL");
        String username = env("USERNAME");
        String password = env("PASSWORD");
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.hikari.jdbc-url", () -> url);
        properties.add("spring.datasource.username", () -> username);
        properties.add("spring.datasource.password", () -> password);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> username);
        properties.add("spring.flyway.password", () -> password);
        properties.add("safepath.media.root", () -> mediaRoot.toString());
    }

    private static String env(String key) {
        return Objects.requireNonNull(System.getenv("SAFEPATH_ADMIN_DELETION_TEST_DB_" + key));
    }

    @BeforeEach
    void seed() {
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(env("URL"));
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo(DATABASE);
        assertThat(jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4");
        jdbc.execute("TRUNCATE TABLE risk_event_medias, risk_events, safe_return_sessions, guardian_registrations, voice_profiles, users");
        owner = member(OWNER_UID);
        otherOwner = member("deletion-other");
        adminId = member("deletion-admin");
        when(roles.isAdmin("deletion-admin")).thenReturn(true);
        target = session(owner, "ENDED");
        threads = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void stopWorkers() throws InterruptedException {
        if (threads != null) {
            threads.shutdownNow();
            assertThat(threads.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        if (target != null) {
            activeSessions.remove(target);
            sessionChannels.remove(target).ifPresent(channels::close);
        }
    }

    @Test
    void deletesAllStatusesAndFilesWhileKeepingOtherSessionsAccountsAndHistory() throws Exception {
        UUID sameOwner = session(owner, "ENDED");
        UUID other = session(otherOwner, "ENDED");
        var kept = List.of(file(event(sameOwner, "PENDING"), false), file(event(other, "CONFIRMED"), false));
        var deleted = new ArrayList<Path>();
        for (String status : List.of("PENDING", "CONFIRMED", "DISMISSED")) {
            long event = event(target, status);
            deleted.add(file(event, false));
            media(event, null, false);
        }

        deletion.deleteSession(actor("deletion-admin"), target);

        assertGone(target, 2, 2);
        for (Path path : deleted) assertThat(path).doesNotExist();
        for (Path path : kept) assertThat(path).exists();
        assertThat(jdbc.queryForList("SELECT id FROM users", Long.class)).containsExactlyInAnyOrder(owner, otherOwner, adminId);
        assertThat(userHistory.getMySessionHistory(owner, 0, 20).items()).extracting(item -> item.sessionId())
                .containsExactly(sameOwner);
        assertThat(adminHistory.getAllSessions(ADMIN, 0, 20).items()).extracting(item -> item.sessionId())
                .containsExactlyInAnyOrder(sameOwner, other);
        expect(HttpStatus.NOT_FOUND, () -> userHistory.getSessionDetail(owner, target, 0, 20));
        expect(HttpStatus.NOT_FOUND, () -> adminHistory.getAdminSessionDetail(ADMIN, target, 0, 20));
        expect(HttpStatus.NOT_FOUND, () -> deletion.deleteSession(ADMIN, target));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "MEMORY", "MEMBER", "GUARDIAN", "ROLE_FAILURE", "MISSING"})
    void deniedDeletionKeepsAllDataAndFiles(String reason) throws Exception {
        Path file = file(event(target, "PENDING"), false);
        switch (reason) {
            case "ACTIVE" -> jdbc.update("UPDATE safe_return_sessions SET status='ACTIVE' WHERE id=?", target);
            case "MEMORY" -> {
                activeSessions.saveSession(new ActiveSession(target, owner, Instant.now()));
                sessionChannels.save(target, channels.open(owner, Set.of(otherOwner)));
            }
            case "GUARDIAN" -> jdbc.update(
                    "INSERT INTO guardian_registrations(user_id, guardian_id, status) VALUES (?, ?, 'ACCEPTED')",
                    owner, otherOwner);
            case "ROLE_FAILURE" -> when(roles.isAdmin("deletion-admin")).thenThrow(new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE, "ADMIN_ROLE_LOOKUP_UNAVAILABLE", "Unavailable"));
            default -> { }
        }
        Actor caller = switch (reason) {
            case "MEMBER" -> actor(OWNER_UID);
            case "GUARDIAN" -> actor("deletion-other");
            default -> actor("deletion-admin");
        };
        HttpStatus expected = switch (reason) {
            case "ACTIVE", "MEMORY" -> HttpStatus.CONFLICT;
            case "MEMBER", "GUARDIAN" -> HttpStatus.FORBIDDEN;
            case "ROLE_FAILURE" -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.NOT_FOUND;
        };
        UUID requested = reason.equals("MISSING") ? UUID.randomUUID() : target;
        expect(expected, () -> deletion.deleteSession(caller, requested));
        assertPresent(target, 1, 1);
        assertThat(file).exists();
        if (reason.equals("MEMORY")) {
            assertThat(activeSessions.findById(target)).isPresent();
            assertThat(channels.exists(sessionChannels.findBySessionId(target).orElseThrow())).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void competingDeleteWaitsAndObservesCommitOrRollback(boolean rollbackFirst) throws Exception {
        UUID other = session(otherOwner, "ENDED");
        int[] blocker = new int[1];
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Future<?> first = threads.submit(() -> tx().executeWithoutResult(status -> {
            deletion.deleteSession(ADMIN, target);
            blocker[0] = pid();
            locked.countDown();
            await(release);
            if (rollbackFirst) status.setRollbackOnly();
        }));
        try {
            await(locked);
            Future<?> second = threads.submit(() -> {
                if (rollbackFirst) deletion.deleteSession(ADMIN, target);
                else expect(HttpStatus.NOT_FOUND, () -> deletion.deleteSession(ADMIN, target));
            });
            awaitBlockedBy(blocker[0]);
            deletion.deleteSession(ADMIN, other);
            assertThat(count("SELECT count(*) FROM safe_return_sessions WHERE id=?", other)).isZero();
            release.countDown();
            first.get(WAIT_SECONDS, TimeUnit.SECONDS);
            second.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(target, 0, 0);
        } finally {
            release.countDown();
        }
    }

    @Test
    void storageFailureRollsBackRowsAndRestoresPreviouslyDeletedFile() throws Exception {
        UUID other = session(otherOwner, "ENDED");
        Path unrelated = file(event(other, "PENDING"), false);
        long firstEvent = event(target, "PENDING");
        Path first = file(firstEvent, false);
        byte[] hash = sha256(first);
        long second = event(target, "DISMISSED");
        media(second, "invalid-local-key", false);

        assertThatThrownBy(() -> deletion.deleteSession(ADMIN, target))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MEDIA_STORAGE_ERROR"));

        assertPresent(target, 2, 2);
        assertThat(sha256(first)).isEqualTo(hash);
        assertThat(sha256(unrelated)).isEqualTo(hash);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void databaseFailureAfterFlushRestoresFileUnlessTheKeyWasReplaced(boolean replaceFile) throws Exception {
        Path file = file(event(target, "CONFIRMED"), false);
        byte[] originalHash = sha256(file);
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
            deletion.deleteSession(ADMIN, target);
            assertGone(target, 0, 0);
            assertThat(file).doesNotExist();
            if (replaceFile) {
                try {
                    Files.write(file, new byte[] {99});
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            jdbc.update("INSERT INTO risk_events(session_id, event_type, description) VALUES (?, 'scream', 'forced FK failure')",
                    target);
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertPresent(target, 1, 1);
        if (replaceFile) assertThat(Files.readAllBytes(file)).containsExactly((byte) 99);
        else assertThat(sha256(file)).isEqualTo(originalHash);
    }

    @Test
    void retentionCommitsBetweenMediaEnumerationAndLockingLookup() throws Exception {
        Path file = file(event(target, "PENDING"), true);
        String key = file.getFileName().toString();
        int[] blocker = new int[1];
        var fileRemoved = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            call.callRealMethod();
            blocker[0] = pid();
            fileRemoved.countDown();
            await(release);
            return null;
        }).when(storage).delete(key);

        Future<?> retaining = threads.submit(() -> assertThat(retention.expireBatch().cleared()).isEqualTo(1));
        try {
            await(fileRemoved);
            Future<?> deleting = threads.submit(() -> deletion.deleteSession(ADMIN, target));
            awaitBlockedBy(blocker[0]);
            assertThat(jdbc.queryForObject("SELECT storage_url FROM risk_event_medias", String.class)).isEqualTo(key);
            release.countDown();
            retaining.get(WAIT_SECONDS, TimeUnit.SECONDS);
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            verify(storage, never()).deleteWithRollback(key);
            assertGone(target, 0, 0);
            assertThat(file).doesNotExist();
        } finally {
            release.countDown();
        }
    }

    @Test
    void retentionWaitsForAdminMediaDeleteAndStillExpiresUnrelatedFile() throws Exception {
        Path file = file(event(target, "PENDING"), true);
        UUID other = session(otherOwner, "ENDED");
        Path unrelated = file(event(other, "PENDING"), true);
        int[] blocker = new int[1];
        var deleted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Future<?> deleting = threads.submit(() -> holdAfter(() -> deletion.deleteSession(ADMIN, target),
                blocker, deleted, release));
        try {
            await(deleted);
            Future<EventMediaRetentionService.BatchResult> retaining = threads.submit(retention::expireBatch);
            awaitBlockedBy(blocker[0]);
            release.countDown();
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(retaining.get(WAIT_SECONDS, TimeUnit.SECONDS).cleared()).isEqualTo(1);
            assertGone(target, 1, 1);
            assertPresent(other, 1, 1);
            assertThat(jdbc.queryForObject("SELECT storage_url FROM risk_event_medias", String.class)).isNull();
            assertThat(file).doesNotExist();
            assertThat(unrelated).doesNotExist();
        } finally {
            release.countDown();
        }
    }

    @Test
    void deletesMoreThanOneHistoryPageAndPreservesUniqueEventKeyConstraint() throws Exception {
        UUID other = session(otherOwner, "ENDED");
        UUID key = UUID.randomUUID();
        jdbc.update("UPDATE risk_events SET event_key=? WHERE id=?", key, event(other, "PENDING"));
        var files = new ArrayList<Path>();
        var statuses = List.of("PENDING", "CONFIRMED", "DISMISSED");
        for (int i = 0; i < 105; i++) {
            long event = event(target, statuses.get(i % statuses.size()));
            if (i % 10 == 0) {
                files.add(file(event, false));
                files.add(file(event, false));
            }
        }
        long start = System.nanoTime();
        deletion.deleteSession(ADMIN, target);
        System.out.printf("Bulk deletion: 105 events, %d files, %d ms%n", files.size(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        assertGone(target, 1, 0);
        for (Path file : files) assertThat(file).doesNotExist();
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO risk_events(session_id,event_type,description,event_key) VALUES (?, 'scream', 'duplicate', ?)",
                other, key)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void withdrawalAndDeletionOverlapInBothCommitOrders(boolean withdrawalFirst) throws Exception {
        UUID other = session(otherOwner, "ENDED");
        event(other, "PENDING");
        media(event(target, "PENDING"), null, false);
        int[] blocker = new int[1];
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Runnable withdraw = () -> users.withdraw(OWNER_UID);
        Runnable delete = () -> deletion.deleteSession(ADMIN, target);
        Future<?> first = threads.submit(() -> holdAfter(withdrawalFirst ? withdraw : delete, blocker, ready, release));
        try {
            await(ready);
            Future<?> second = threads.submit(() -> {
                if (withdrawalFirst) expect(HttpStatus.NOT_FOUND, delete);
                else withdraw.run();
            });
            awaitBlockedBy(blocker[0]);
            release.countDown();
            first.get(WAIT_SECONDS, TimeUnit.SECONDS);
            second.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(target, 1, 0);
            assertPresent(other, 1, 0);
            assertThat(count("SELECT count(*) FROM users WHERE id=?", owner)).isZero();
            assertThat(count("SELECT count(*) FROM users WHERE id=?", otherOwner)).isOne();
        } finally {
            release.countDown();
        }
    }

    @Test
    void withdrawalWaitsBeforeTakingChildLocksWhenAdminOwnsUserLock() throws Exception {
        UUID other = session(otherOwner, "ENDED");
        event(other, "PENDING");
        media(event(target, "PENDING"), null, false);
        int[] blocker = new int[1];
        var sessionLocked = new CountDownLatch(1);
        var continueDeletion = new CountDownLatch(1);
        doAnswer(call -> {
            blocker[0] = pid();
            sessionLocked.countDown();
            await(continueDeletion);
            return call.callRealMethod();
        }).when(AopTestUtils.<RiskSessionBridge>getUltimateTargetObject(bridge)).findActiveSession(target);

        Future<?> deleting = threads.submit(() -> deletion.deleteSession(ADMIN, target));
        try {
            await(sessionLocked);
            Future<?> withdrawing = threads.submit(() -> users.withdraw(OWNER_UID));
            awaitBlockedBy(blocker[0]);
            assertPresent(target, 1, 1);
            continueDeletion.countDown();
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            withdrawing.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(target, 1, 0);
            assertPresent(other, 1, 0);
            assertThat(count("SELECT count(*) FROM users WHERE id=?", owner)).isZero();
        } finally {
            continueDeletion.countDown();
        }
    }

    @Test
    void otherSessionOfSameOwnerWaitsButDifferentOwnerCanDelete() throws Exception {
        UUID sameOwner = session(owner, "ENDED");
        UUID differentOwner = session(otherOwner, "ENDED");
        int[] blocker = new int[1];
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Future<?> first = threads.submit(() -> holdAfter(() -> deletion.deleteSession(ADMIN, target),
                blocker, ready, release));
        try {
            await(ready);
            Future<?> second = threads.submit(() -> deletion.deleteSession(ADMIN, sameOwner));
            awaitBlockedBy(blocker[0]);
            deletion.deleteSession(ADMIN, differentOwner);
            assertGone(differentOwner, 0, 0);
            release.countDown();
            first.get(WAIT_SECONDS, TimeUnit.SECONDS);
            second.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(sameOwner, 0, 0);
        } finally {
            release.countDown();
        }
    }

    @Test
    void withdrawalRejectsStoredMediaBeforeDeletingAnyRows() throws Exception {
        Path media = file(event(target, "PENDING"), false);
        assertThatThrownBy(() -> users.withdraw(OWNER_UID))
                .isInstanceOf(UserOperations.FileDeletionUnavailableException.class);
        assertPresent(target, 1, 1);
        assertThat(media).exists();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void committedCreationIsDeletedAndLaterCreationReturnsNotFound(boolean keyed) {
        var request = request(keyed);
        assertThat(risks.createOrReuseEvent(new Actor(owner, false), request).created()).isTrue();
        deletion.deleteSession(ADMIN, target);
        expect(HttpStatus.NOT_FOUND, () -> risks.createOrReuseEvent(new Actor(owner, false), request));
        assertGone(target, 0, 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void creationWaitsForAdminDeleteCommitAndReturnsNotFound(boolean keyed) throws Exception {
        verifyCreationAfterAdminDelete(keyed, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void creationContinuesAfterAdminDeleteRollsBack(boolean keyed) throws Exception {
        verifyCreationAfterAdminDelete(keyed, true);
    }

    private void verifyCreationAfterAdminDelete(boolean keyed, boolean rollback) throws Exception {
        var request = request(keyed);
        var member = new Actor(owner, false);
        int[] blocker = new int[1];
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Future<?> deleting = threads.submit(() -> tx().executeWithoutResult(status -> {
            deletion.deleteSession(ADMIN, target);
            blocker[0] = pid();
            ready.countDown();
            await(release);
            if (rollback) status.setRollbackOnly();
        }));
        try {
            await(ready);
            Future<?> creating = threads.submit(() -> {
                if (rollback) assertThat(risks.createOrReuseEvent(member, request).created()).isTrue();
                else expect(HttpStatus.NOT_FOUND, () -> risks.createOrReuseEvent(member, request));
            });
            awaitBlockedBy(blocker[0]);
            release.countDown();
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            creating.get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (rollback) assertPresent(target, 1, 0);
            else assertGone(target, 0, 0);
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void adminDeleteWaitsForCreationAndRemovesItsCommittedEvent(boolean keyed) throws Exception {
        var request = request(keyed);
        var member = new Actor(owner, false);
        int[] blocker = new int[1];
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            Object snapshot = call.callRealMethod();
            blocker[0] = pid();
            locked.countDown();
            await(release);
            return snapshot;
        }).when(AopTestUtils.<RiskSessionBridge>getUltimateTargetObject(bridge)).ensurePersistedOwner(member, target);

        Future<RiskService.EventCreation> creating = threads.submit(() -> risks.createOrReuseEvent(member, request));
        try {
            await(locked);
            Future<?> deleting = threads.submit(() -> deletion.deleteSession(ADMIN, target));
            awaitBlockedBy(blocker[0]);
            release.countDown();
            assertThat(creating.get(WAIT_SECONDS, TimeUnit.SECONDS).created()).isTrue();
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(target, 0, 0);
        } finally {
            release.countDown();
        }
    }

    @Test
    void baselineEventKeyReplayCanReturnAnEventDeletedAfterItsLookup() throws Exception {
        var member = new Actor(owner, false);
        var request = request(true);
        long eventId = risks.createOrReuseEvent(member, request).response().id();
        var read = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        // Use the same Spring Data query in the request transaction while pausing its return.
        var repository = new JpaRepositoryFactory(entityManager).getRepository(RiskEventRepository.class);
        doAnswer(call -> {
            var event = repository.findWithSessionByEventKey(request.eventKey());
            read.countDown();
            await(release);
            return event;
        }).when(events).findWithSessionByEventKey(request.eventKey());
        Future<RiskService.EventCreation> replay = threads.submit(() -> risks.createOrReuseEvent(member, request));
        try {
            await(read);
            deletion.deleteSession(ADMIN, target);
            release.countDown();
            var result = replay.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(result.created()).isFalse();
            assertThat(result.response().id()).isEqualTo(eventId);
            assertGone(target, 0, 0);
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void withdrawalWaitsForAdminRollbackAndRechecksRestoredFiles(boolean hasFile) throws Exception {
        long event = event(target, "PENDING");
        Path stored = hasFile ? file(event, false) : null;
        if (!hasFile) media(event, null, false);
        byte[] original = hasFile ? sha256(stored) : null;
        UUID unrelated = session(otherOwner, "ENDED");

        withWaitingOperation(() -> deletion.deleteSession(ADMIN, target), true, () -> {
            if (hasFile) {
                assertThatThrownBy(() -> users.withdraw(OWNER_UID))
                        .isInstanceOf(UserOperations.FileDeletionUnavailableException.class);
            } else {
                users.withdraw(OWNER_UID);
            }
        });

        if (hasFile) {
            assertPresent(target, 1, 1);
            assertThat(sha256(stored)).isEqualTo(original);
        } else {
            assertGone(target, 0, 0);
        }
        assertThat(count("SELECT count(*) FROM users WHERE id=?", owner)).isEqualTo(hasFile ? 1 : 0);
        assertPresent(unrelated, 0, 0);
    }

    @Test
    void adminWaitsForWithdrawalRollbackAndDeletesRevalidatedSession() throws Exception {
        media(event(target, "PENDING"), null, false);
        UUID unrelated = session(otherOwner, "ENDED");
        withWaitingOperation(() -> users.withdraw(OWNER_UID), true, () -> deletion.deleteSession(ADMIN, target));

        assertGone(target, 0, 0);
        assertThat(count("SELECT count(*) FROM users WHERE id=?", owner)).isOne();
        assertPresent(unrelated, 0, 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void firstSnapshotCanCommitWhileAdminDeletionIsStillUncommitted(boolean rollback) throws Exception {
        UUID active = UUID.randomUUID();
        openActiveSession(active);
        var request = firstSnapshotRequest(active, !rollback);
        try {
            assertThat(count("SELECT count(*) FROM safe_return_sessions WHERE id=?", active)).isZero();
            var deleted = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            Future<?> deleting = threads.submit(() -> tx().executeWithoutResult(status -> {
                deletion.deleteSession(ADMIN, target);
                deleted.countDown();
                await(release);
                if (rollback) status.setRollbackOnly();
            }));
            try {
                await(deleted);
                Future<RiskService.EventCreation> creating =
                        threads.submit(() -> risks.createOrReuseEvent(new Actor(owner, false), request));
                // On PostgreSQL, Hibernate's FOR NO KEY UPDATE allows the FK's KEY SHARE.
                assertThat(creating.get(WAIT_SECONDS, TimeUnit.SECONDS).created()).isTrue();
                assertThat(deleting.isDone()).isFalse();
                assertPresent(target, 0, 0);
                release.countDown();
                deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }

            assertPresent(active, 1, 0);
            assertThat(jdbc.queryForObject("SELECT status FROM safe_return_sessions WHERE id=?", String.class, active))
                    .isEqualTo("ACTIVE");
            assertThat(activeSessions.findById(active)).isPresent();
            assertThat(count("SELECT count(*) FROM safe_return_sessions WHERE id=?", target))
                    .isEqualTo(rollback ? 1 : 0);
        } finally {
            closeActiveFixture(active);
        }
    }

    @Test
    void adminCanDeleteItsTargetWhileFirstSnapshotIsStillUncommitted() throws Exception {
        UUID active = UUID.randomUUID();
        openActiveSession(active);
        var member = new Actor(owner, false);
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            Object snapshot = call.callRealMethod();
            inserted.countDown();
            await(release);
            return snapshot;
        }).when(AopTestUtils.<RiskSessionBridge>getUltimateTargetObject(bridge)).ensurePersistedOwner(member, active);
        Future<RiskService.EventCreation> creating =
                threads.submit(() -> risks.createOrReuseEvent(member, firstSnapshotRequest(active, true)));
        try {
            await(inserted);
            assertThat(count("SELECT count(*) FROM safe_return_sessions WHERE id=?", active)).isZero();
            Future<?> deleting = threads.submit(() -> deletion.deleteSession(ADMIN, target));
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(creating.isDone()).isFalse();
            assertGone(target, 0, 0);
            release.countDown();
            assertThat(creating.get(WAIT_SECONDS, TimeUnit.SECONDS).created()).isTrue();
            assertGone(target, 1, 0);
            assertPresent(active, 1, 0);
        } finally {
            release.countDown();
            closeActiveFixture(active);
        }
    }

    @Test
    void firstSnapshotFkWaitsForConflictingJdbcUpdateLock() throws Exception {
        UUID active = UUID.randomUUID();
        openActiveSession(active);
        var request = firstSnapshotRequest(active, false);
        try {
            withWaitingOperation(this::lockOwnerForFixture, false,
                    () -> assertThat(risks.createOrReuseEvent(new Actor(owner, false), request).created()).isTrue());
            assertPresent(active, 1, 0);
            assertPresent(target, 0, 0);
        } finally {
            closeActiveFixture(active);
        }
    }

    @Test
    void activeAdminDeleteIsRejectedBeforeOwnerCanEndNormally() {
        UUID active = session(owner, "ACTIVE");
        String channel = openActiveSession(active);
        try {
            expect(HttpStatus.CONFLICT, () -> deletion.deleteSession(ADMIN, active));
            assertThat(activeSessions.findById(active)).isPresent();
            assertThat(channels.exists(channel)).isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM safe_return_sessions WHERE id=?", String.class, active))
                    .isEqualTo("ACTIVE");
            safeReturn.endSession(active, owner);
            assertEndedAndCleaned(active, channel);
            deletion.deleteSession(ADMIN, active);
            assertGone(active, 0, 0);
        } finally {
            closeActiveFixture(active);
        }
    }

    @Test
    void adminWaitsForEndCommitButRejectsWhileActiveSessionMonitorIsStillHeld() throws Exception {
        UUID active = session(owner, "ACTIVE");
        String channel = openActiveSession(active);
        int[] blocker = new int[1];
        var snapshotUpdated = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        var committed = new CountDownLatch(1);
        var allowCleanup = new CountDownLatch(1);
        doAnswer(call -> {
            call.callRealMethod();
            blocker[0] = pid();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    committed.countDown();
                    await(allowCleanup);
                }
            });
            snapshotUpdated.countDown();
            await(allowCommit);
            return null;
        }).when(AopTestUtils.<RiskSessionBridge>getUltimateTargetObject(bridge))
                .endSnapshot(eq(active), eq(owner), any(Instant.class));

        Future<?> ending = threads.submit(() -> safeReturn.endSession(active, owner));
        try {
            await(snapshotUpdated);
            Future<?> deleting = threads.submit(() -> expect(HttpStatus.CONFLICT, () -> deletion.deleteSession(ADMIN, active)));
            awaitBlockedBy(blocker[0]);
            allowCommit.countDown();
            await(committed);
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(activeSessions.findById(active)).isPresent();
            assertThat(channels.exists(channel)).isTrue();
            allowCleanup.countDown();
            ending.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertEndedAndCleaned(active, channel);
            deletion.deleteSession(ADMIN, active);
            assertGone(active, 0, 0);
        } finally {
            allowCommit.countDown();
            allowCleanup.countDown();
            closeActiveFixture(active);
        }
    }

    @Test
    void adminRechecksLatestEndedStateAfterWaitingOnUserRow() throws Exception {
        UUID active = session(owner, "ACTIVE");
        String channel = openActiveSession(active);
        int[] blocker = new int[1];
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Future<?> holding = threads.submit(() -> holdAfter(this::lockOwnerForFixture, blocker, locked, release));
        try {
            await(locked);
            Future<?> deleting = threads.submit(() -> deletion.deleteSession(ADMIN, active));
            awaitBlockedBy(blocker[0]);
            safeReturn.endSession(active, owner);
            assertEndedAndCleaned(active, channel);
            release.countDown();
            holding.get(WAIT_SECONDS, TimeUnit.SECONDS);
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(active, 0, 0);
        } finally {
            release.countDown();
            closeActiveFixture(active);
        }
    }

    @Test
    void adminReturnsNotFoundWhenOnlySessionDisappearsWhileWaitingForOwner() throws Exception {
        int[] blocker = new int[1];
        var locked = new CountDownLatch(1);
        var removeSession = new CountDownLatch(1);
        Future<?> removing = threads.submit(() -> tx().executeWithoutResult(status -> {
            lockOwnerForFixture();
            blocker[0] = pid();
            locked.countDown();
            await(removeSession);
            assertThat(jdbc.update("DELETE FROM safe_return_sessions WHERE id=?", target)).isOne();
        }));
        try {
            await(locked);
            Future<?> deleting = threads.submit(() -> expect(HttpStatus.NOT_FOUND, () -> deletion.deleteSession(ADMIN, target)));
            awaitBlockedBy(blocker[0]);
            removeSession.countDown();
            removing.get(WAIT_SECONDS, TimeUnit.SECONDS);
            deleting.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(target, 0, 0);
            assertThat(count("SELECT count(*) FROM users WHERE id=?", owner)).isOne();
            verify(events, never()).findByUserIdAndSessionId(eq(owner), eq(target), any());
        } finally {
            removeSession.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void crossSessionKeyConflictReturnsHttpConflictEvenIfWinnerIsDeleted(boolean deleteWinner) throws Exception {
        UUID competingSession = session(otherOwner, "ENDED");
        UUID key = UUID.randomUUID();
        var request = new EventRequest(competingSession, "scream", "cross-session conflict", Instant.now(), key);
        var repository = new JpaRepositoryFactory(entityManager).getRepository(RiskEventRepository.class);
        var firstLookup = new CountDownLatch(1);
        var allowInsert = new CountDownLatch(1);
        var lostInsert = new CountDownLatch(1);
        var allowReread = new CountDownLatch(1);
        var lookups = new AtomicInteger();
        var insertAttempts = new AtomicInteger();
        doAnswer(call -> {
            var row = repository.findWithSessionByEventKey(key);
            if (lookups.incrementAndGet() == 1) {
                assertThat(row).isEmpty();
                firstLookup.countDown();
                await(allowInsert);
            } else if (deleteWinner) {
                assertThat(row).isEmpty();
            } else {
                assertThat(row).hasValueSatisfying(event -> assertThat(event.getSessionId()).isEqualTo(target));
            }
            return row;
        }).when(events).findWithSessionByEventKey(key);
        doAnswer(call -> {
            insertAttempts.incrementAndGet();
            int inserted = repository.insertIfEventKeyAbsent(call.getArgument(0), call.getArgument(1),
                    call.getArgument(2), call.getArgument(3), call.getArgument(4), call.getArgument(5));
            assertThat(inserted).isZero();
            lostInsert.countDown();
            await(allowReread);
            return inserted;
        }).when(events).insertIfEventKeyAbsent(eq(competingSession), eq(key), any(), any(), any(), any());

        when(tokens.verifyIdToken("competing-token")).thenReturn("deletion-other");
        var httpRequest = post("/api/risk-events")
                .header("Authorization", "Bearer competing-token")
                .contentType("application/json")
                .content(new JsonMapper().writeValueAsString(request));
        Future<?> competing = threads.submit(() -> mvc.perform(httpRequest)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(result -> assertThat(result.getResolvedException()).isExactlyInstanceOf(ApiException.class))
                .andReturn());
        try {
            await(firstLookup);
            long winnerId = event(target, "PENDING");
            jdbc.update("UPDATE risk_events SET event_key=? WHERE id=?", key, winnerId);
            media(winnerId, null, false);
            allowInsert.countDown();
            await(lostInsert);
            assertThat(count("SELECT count(*) FROM risk_events WHERE event_key=?", key)).isOne();
            if (deleteWinner) {
                deletion.deleteSession(ADMIN, target);
                assertGone(target, 0, 0);
            }
            allowReread.countDown();
            competing.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(lookups.get()).isEqualTo(2);
            assertThat(insertAttempts.get()).isOne();
            assertThat(count("SELECT count(*) FROM risk_events WHERE event_key=?", key)).isEqualTo(deleteWinner ? 0 : 1);
            assertPresent(competingSession, 0, 0);
            if (deleteWinner) {
                assertGone(target, 0, 0);
            } else {
                assertPresent(target, 1, 1);
                assertThat(count("SELECT count(*) FROM risk_events WHERE id=? AND event_key=?", winnerId, key)).isOne();
            }
        } finally {
            allowInsert.countDown();
            allowReread.countDown();
        }
    }

    @Test
    void voiceProfileRestrictionRemainsAfterWaitingForAdminDeletion() throws Exception {
        jdbc.update("""
                INSERT INTO voice_profiles(user_id, speaker_embedding, audio_file_url, baseline_volume,
                    baseline_pitch, model_version, consented_at)
                VALUES (?, ARRAY[0.1]::real[], 'fixture.wav', 1, 1, 'fixture', CURRENT_TIMESTAMP)
                """, owner);
        withWaitingOperation(() -> deletion.deleteSession(ADMIN, target), false,
                () -> assertThatThrownBy(() -> users.withdraw(OWNER_UID))
                        .isInstanceOf(UserOperations.FileDeletionUnavailableException.class));

        assertGone(target, 0, 0);
        assertThat(count("SELECT count(*) FROM users WHERE id=?", owner)).isOne();
        assertThat(count("SELECT count(*) FROM voice_profiles WHERE user_id=?", owner)).isOne();
        UUID next = session(owner, "ENDED");
        deletion.deleteSession(ADMIN, next);
        assertGone(next, 0, 0);
    }

    @Test
    void bulkDeletionMeasuresObservedUserLockWindowAndSameOwnerWait() throws Exception {
        var files = new ArrayList<Path>();
        var statuses = List.of("PENDING", "CONFIRMED", "DISMISSED");
        for (int i = 0; i < 105; i++) {
            long eventId = event(target, statuses.get(i % statuses.size()));
            if (i % 10 == 0) {
                files.add(file(eventId, false));
                files.add(file(eventId, false));
            }
        }
        UUID sameOwner = session(owner, "ENDED");
        UUID differentOwner = session(otherOwner, "ENDED");
        int[] blocker = new int[1];
        var locked = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var ownerLocked = new AtomicLong();
        var paused = new AtomicLong();
        var committed = new AtomicLong();
        var secondStarted = new AtomicLong();
        var secondFinished = new AtomicLong();
        doAnswer(call -> {
            ownerLocked.set(System.nanoTime());
            blocker[0] = pid();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    committed.set(System.nanoTime());
                }
            });
            locked.countDown();
            await(proceed);
            paused.set(System.nanoTime() - ownerLocked.get());
            return call.callRealMethod();
        }).when(AopTestUtils.<RiskSessionBridge>getUltimateTargetObject(bridge)).findActiveSession(target);

        long started = System.nanoTime();
        Future<?> first = threads.submit(() -> deletion.deleteSession(ADMIN, target));
        try {
            await(locked);
            Future<?> second = threads.submit(() -> {
                secondStarted.set(System.nanoTime());
                deletion.deleteSession(ADMIN, sameOwner);
                secondFinished.set(System.nanoTime());
            });
            awaitBlockedBy(blocker[0]);
            deletion.deleteSession(ADMIN, differentOwner);
            assertThat(count("SELECT count(*) FROM safe_return_sessions WHERE id=?", differentOwner)).isZero();
            proceed.countDown();
            first.get(WAIT_SECONDS, TimeUnit.SECONDS);
            second.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertGone(target, 0, 0);
            assertGone(sameOwner, 0, 0);
            for (Path file : files) assertThat(file).doesNotExist();
            System.out.printf("Lock cost: 105 events, %d x %d bytes, service-to-commit=%d ms, "
                            + "post-lock-to-commit=%d ms, fixture-pause=%d ms, same-owner-call=%d ms%n",
                    files.size(), CONTENT.length, millis(committed.get() - started),
                    millis(committed.get() - ownerLocked.get()), millis(paused.get()),
                    millis(secondFinished.get() - secondStarted.get()));
        } finally {
            proceed.countDown();
        }
    }

    private void withWaitingOperation(Runnable first, boolean rollback, Runnable second) throws Exception {
        int[] blocker = new int[1];
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Future<?> holding = threads.submit(() -> tx().executeWithoutResult(status -> {
            first.run();
            blocker[0] = pid();
            locked.countDown();
            await(release);
            if (rollback) status.setRollbackOnly();
        }));
        try {
            await(locked);
            Future<?> waiting = threads.submit(second);
            awaitBlockedBy(blocker[0]);
            release.countDown();
            holding.get(WAIT_SECONDS, TimeUnit.SECONDS);
            waiting.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
    }

    private String openActiveSession(UUID id) {
        activeSessions.saveSession(new ActiveSession(id, owner, Instant.now()));
        String channel = channels.open(owner, Set.of(otherOwner));
        sessionChannels.save(id, channel);
        return channel;
    }

    private void closeActiveFixture(UUID id) {
        activeSessions.remove(id);
        sessionChannels.remove(id).ifPresent(channels::close);
    }

    private void assertEndedAndCleaned(UUID id, String channel) {
        assertThat(jdbc.queryForObject("SELECT status FROM safe_return_sessions WHERE id=?", String.class, id))
                .isEqualTo("ENDED");
        assertThat(activeSessions.findById(id)).isEmpty();
        assertThat(sessionChannels.findBySessionId(id)).isEmpty();
        assertThat(channels.exists(channel)).isFalse();
    }

    private EventRequest firstSnapshotRequest(UUID id, boolean keyed) {
        return new EventRequest(id, "scream", "first snapshot", Instant.now(), keyed ? UUID.randomUUID() : null);
    }

    private void lockOwnerForFixture() {
        assertThat(jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, owner))
                .isEqualTo(owner);
    }

    private static long millis(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }

    private void holdAfter(Runnable operation, int[] blocker, CountDownLatch ready, CountDownLatch release) {
        tx().executeWithoutResult(status -> {
            operation.run();
            blocker[0] = pid();
            ready.countDown();
            await(release);
        });
    }

    private TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    private int pid() {
        return jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
    }

    private void awaitBlockedBy(int blocker) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        do {
            boolean blocked = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname = current_database()
                             AND ? = ANY(pg_blocking_pids(pid)))
                    """, Boolean.class, blocker));
            if (blocked) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No PostgreSQL waiter observed for backend " + blocker);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private Actor actor(String uid) {
        return currentUser.resolve(UsernamePasswordAuthenticationToken.authenticated(uid, null, List.of()));
    }

    private EventRequest request(boolean keyed) {
        return new EventRequest(target, "scream", "delayed risk", Instant.parse("2026-11-29T01:00:00Z"),
                keyed ? UUID.randomUUID() : null);
    }

    private long member(String uid) {
        return jdbc.queryForObject("""
                INSERT INTO users(firebase_uid, name, email, phone_hash, phone_encrypted)
                VALUES (?, 'Fixture', ?, ?, 'fixture') RETURNING id
                """, Long.class, uid, uid + "@example.invalid", uid);
    }

    private UUID session(long user, String state) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO safe_return_sessions(id,user_id,status,started_at) VALUES (?,?,?,CURRENT_TIMESTAMP)",
                id, user, state);
        return id;
    }

    private long event(UUID session, String state) {
        return jdbc.queryForObject("""
                INSERT INTO risk_events(session_id,event_type,description,status)
                VALUES (?, 'scream', 'fixture', ?) RETURNING id
                """, Long.class, session, state);
    }

    private void media(long event, String key, boolean expired) {
        jdbc.update("""
                INSERT INTO risk_event_medias(event_id,media_type,file_name,storage_url,uploaded_at)
                VALUES (?, 'AUDIO', 'fixture.wav', ?, CURRENT_TIMESTAMP - (? * interval '1 day'))
                """, event, key, expired ? 8 : 0);
    }

    private Path file(long event, boolean expired) throws Exception {
        String key = UUID.randomUUID().toString();
        Path file = Files.write(mediaRoot.resolve(key), CONTENT);
        media(event, key, expired);
        return file;
    }

    private static byte[] sha256(Path path) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private void assertGone(UUID id, long remainingEvents, long remainingMedia) {
        assertThat(count("SELECT count(*) FROM safe_return_sessions WHERE id=?", id)).isZero();
        assertThat(count("SELECT count(*) FROM risk_events WHERE session_id=?", id)).isZero();
        assertThat(count("SELECT count(*) FROM risk_events")).isEqualTo(remainingEvents);
        assertThat(count("SELECT count(*) FROM risk_event_medias")).isEqualTo(remainingMedia);
    }

    private void assertPresent(UUID id, int eventCount, int mediaCount) {
        assertThat(count("SELECT count(*) FROM safe_return_sessions WHERE id=?", id)).isOne();
        assertThat(count("SELECT count(*) FROM risk_events WHERE session_id=?", id)).isEqualTo(eventCount);
        assertThat(count("""
                SELECT count(*) FROM risk_event_medias m JOIN risk_events e ON e.id=m.event_id WHERE e.session_id=?
                """, id)).isEqualTo(mediaCount);
    }

    private static void expect(HttpStatus status, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.status()).isEqualTo(status));
    }
}
