package com.safepath.backend.safety.facility.cctv;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.safepath.backend.safety.service.SafetyFacilitySyncService;

import org.junit.jupiter.api.Test;

class CctvSyncSchedulerTest {
    @Test
    void retriesInitialCheckAfterDatabaseFailure() {
        CctvSyncService syncService = mock(CctvSyncService.class);
        SafetyFacilitySyncService facilitySyncService = mock(SafetyFacilitySyncService.class);
        when(facilitySyncService.hasFacilities("CCTV"))
                .thenThrow(new IllegalStateException("database unavailable"))
                .thenReturn(true);
        CctvSyncScheduler scheduler = new CctvSyncScheduler(syncService, facilitySyncService, 1, 0);

        assertThrows(IllegalStateException.class, scheduler::sync);
        scheduler.sync();

        verify(facilitySyncService, org.mockito.Mockito.times(2)).hasFacilities("CCTV");
        verifyNoInteractions(syncService);
    }

    @Test
    void syncsAllPages() {
        CctvSyncService syncService = mock(CctvSyncService.class);
        SafetyFacilitySyncService facilitySyncService = mock(SafetyFacilitySyncService.class);
        when(syncService.syncAll(1, 100)).thenReturn(new CctvSyncService.SyncResult(100, 381_469, 1, 0));
        CctvSyncScheduler scheduler = new CctvSyncScheduler(syncService, facilitySyncService, 1, 100);

        scheduler.sync();

        verify(syncService).syncAll(1, 100);
    }

    @Test
    void skipsInitialSyncWhenFacilitiesAlreadyExist() {
        CctvSyncService syncService = mock(CctvSyncService.class);
        SafetyFacilitySyncService facilitySyncService = mock(SafetyFacilitySyncService.class);
        when(facilitySyncService.hasFacilities("CCTV")).thenReturn(true);
        when(syncService.syncAll(1, 0)).thenReturn(new CctvSyncService.SyncResult(1, 1, 0, 1));
        CctvSyncScheduler scheduler = new CctvSyncScheduler(syncService, facilitySyncService, 1, 0);

        scheduler.sync();

        verifyNoInteractions(syncService);

        scheduler.sync();

        verify(syncService).syncAll(1, 0);
    }
}
