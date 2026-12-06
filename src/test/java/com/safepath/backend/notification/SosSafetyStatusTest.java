package com.safepath.backend.notification;

import com.safepath.backend.session.model.ActiveSession;
import com.safepath.backend.session.model.SafetyStatus;
import com.safepath.backend.session.store.ActiveSessionStore;
import com.safepath.backend.session.store.SelectedGuardianStore;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SosSafetyStatusTest {
    @Test
    void sosSetsOnlySendersActiveSessionToEmergencyEvenWithoutGuardianTokens() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var sessions = new ActiveSessionStore();
        var sender = new ActiveSession(UUID.randomUUID(), 42L, Instant.now());
        var other = new ActiveSession(UUID.randomUUID(), 43L, Instant.now());
        sessions.saveSession(sender);
        sessions.saveSession(other);
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(42L);
        when(row.getString("name")).thenReturn("User");
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), eq("uid")))
                .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(row, 0)));
        when(jdbc.queryForList(anyString(), eq(String.class), eq(42L))).thenReturn(List.of());
        var service = new NotificationService(jdbc, sessions, new SelectedGuardianStore(sessions));
        assertEquals(new NotificationService.SosAlertResult(0, 0), service.sendSosToGuardians("uid").orElseThrow());
        assertEquals(SafetyStatus.EMERGENCY, sender.safetyStatus());
        assertEquals(SafetyStatus.SAFE, other.safetyStatus());
        sessions.remove(sender.id());
        assertEquals(new NotificationService.SosAlertResult(0, 0), service.sendSosToGuardians("uid").orElseThrow());
    }
}
