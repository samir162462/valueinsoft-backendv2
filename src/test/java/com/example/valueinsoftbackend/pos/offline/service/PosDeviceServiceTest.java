package com.example.valueinsoftbackend.pos.offline.service;

import com.example.valueinsoftbackend.pos.offline.config.OfflinePosProperties;
import com.example.valueinsoftbackend.pos.offline.dto.request.DeviceHeartbeatRequest;
import com.example.valueinsoftbackend.pos.offline.dto.request.RegisterPosDeviceRequest;
import com.example.valueinsoftbackend.pos.offline.dto.response.DeviceHeartbeatResponse;
import com.example.valueinsoftbackend.pos.offline.dto.response.RegisterPosDeviceResponse;
import com.example.valueinsoftbackend.pos.offline.enums.PosClientType;
import com.example.valueinsoftbackend.pos.offline.enums.PosDeviceStatus;
import com.example.valueinsoftbackend.pos.offline.exception.OfflineSyncException;
import com.example.valueinsoftbackend.pos.offline.model.PosDeviceModel;
import com.example.valueinsoftbackend.pos.offline.repository.PosDeviceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Device registration, heartbeat, and the offline-sync admission gate.
 *
 * <p>Three things here decide whether a physical till can trade while disconnected, so the tests
 * are weighted accordingly.
 *
 * <p>Registration must be idempotent on {@code deviceCode}: a reinstalled app re-registers, and a
 * second device row would split that till's sync and idempotency history in two. It is, and that
 * is pinned.
 *
 * <p>{@code validateDeviceForOfflineSync} is the gate itself, and the enum it switches on has
 * exactly three values, so the tests cover all of them plus the not-found case — there is no
 * fourth status that could slip through unchecked.
 *
 * <p>The registration <em>response</em> is the weak point, and it is pinned as-is rather than
 * changed: on the new-device branch the service constructs the reply from literals instead of
 * reading back what was persisted. See
 * {@link #aNewlyRegisteredDeviceIsDescribedFromLiteralsRatherThanFromTheRow}.
 */
class PosDeviceServiceTest {

    private static final long COMPANY_ID = 7L;
    private static final long BRANCH_ID = 3L;
    private static final long DEVICE_ID = 4400L;
    private static final String DEVICE_CODE = "TILL-01";
    private static final String PRINCIPAL = "amina : Cashier";

    private PosDeviceRepository deviceRepo;
    private OfflinePosProperties props;
    private AuditLogService auditLogService;
    private PosDeviceService service;

    @BeforeEach
    void setUp() {
        deviceRepo = Mockito.mock(PosDeviceRepository.class);
        auditLogService = Mockito.mock(AuditLogService.class);

        // Real properties: a bare mock would report the default offline window as 0.
        props = new OfflinePosProperties();

        service = new PosDeviceService(deviceRepo, props, auditLogService);
    }

    // ---------------------------------------------------------------------
    // registerDevice
    // ---------------------------------------------------------------------

    @Test
    void registeringAnUnknownDeviceCodeInsertsItAndReturnsTheNewId() {
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.empty());
        when(deviceRepo.insertDevice(anyLong(), anyLong(), anyString(), nullable(String.class),
                any(), nullable(String.class), nullable(String.class), nullable(Long.class)))
                .thenReturn(DEVICE_ID);

        RegisterPosDeviceResponse response = service.registerDevice(registerRequest(), PRINCIPAL);

        assertEquals(DEVICE_ID, response.deviceId());
        assertEquals(DEVICE_CODE, response.deviceCode());
        verify(deviceRepo).insertDevice(COMPANY_ID, BRANCH_ID, DEVICE_CODE, "Front till",
                PosClientType.REACT_NATIVE_ANDROID, "android", "1.4.0", null);
    }

    @Test
    void reRegisteringAKnownDeviceCodeReturnsTheExistingRowAndInsertsNothing() {
        // The idempotency that matters most in this class. A till that reinstalls its app
        // re-registers with the same code; a second row would give it a second device id and split
        // its sync history and idempotency records across both.
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 48)));

        RegisterPosDeviceResponse response = service.registerDevice(registerRequest(), PRINCIPAL);

        assertEquals(DEVICE_ID, response.deviceId());
        verify(deviceRepo, never()).insertDevice(anyLong(), anyLong(), anyString(), any(),
                any(), any(), any(), any());
    }

    @Test
    void anExistingDeviceIsDescribedFromItsPersistedRow() {
        // The existing-device branch reports what is actually stored, including a device an admin
        // has since blocked or granted a longer offline window.
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.of(device(PosDeviceStatus.BLOCKED, true, 72)));

        RegisterPosDeviceResponse response = service.registerDevice(registerRequest(), PRINCIPAL);

        assertEquals(PosDeviceStatus.BLOCKED, response.status());
        assertEquals(true, response.allowedOffline());
        assertEquals(72, response.maxOfflineHours());
    }

    @Test
    void aNewlyRegisteredDeviceIsDescribedFromLiteralsRatherThanFromTheRow() {
        // Recorded, not endorsed. insertDevice returns only the new id, and the service never
        // reads the row back — it reports status=ACTIVE, allowedOffline=false and the properties
        // default, all three constructed rather than observed. If the table's column defaults ever
        // disagree with these literals, the client is told something untrue about a device it is
        // about to rely on. The allowedOffline=false is the load-bearing one: it is exactly the
        // flag validateDeviceForOfflineSync rejects on, so a freshly registered till is told it
        // cannot trade offline whether or not the stored row agrees.
        props.setMaxOfflineHoursDefault(24);
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.empty());
        when(deviceRepo.insertDevice(anyLong(), anyLong(), anyString(), nullable(String.class),
                any(), nullable(String.class), nullable(String.class), nullable(Long.class)))
                .thenReturn(DEVICE_ID);

        RegisterPosDeviceResponse response = service.registerDevice(registerRequest(), PRINCIPAL);

        assertEquals(PosDeviceStatus.ACTIVE, response.status());
        assertFalse(response.allowedOffline(), "a new device is reported as offline-disallowed");
        assertEquals(24, response.maxOfflineHours());
        verify(deviceRepo, never()).findById(anyLong(), anyLong(), anyLong());
    }

    @Test
    void theRegisteredByUserIsNotResolvedFromThePrincipal() {
        // A known TODO in the service: the principal is written into the audit message but the
        // registered_by column is passed null, so the device row itself records nobody. Pinned so
        // that wiring up the lookup is a visible change.
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.empty());
        when(deviceRepo.insertDevice(anyLong(), anyLong(), anyString(), nullable(String.class),
                any(), nullable(String.class), nullable(String.class), nullable(Long.class)))
                .thenReturn(DEVICE_ID);

        service.registerDevice(registerRequest(), PRINCIPAL);

        verify(deviceRepo).insertDevice(anyLong(), anyLong(), anyString(), nullable(String.class),
                any(), nullable(String.class), nullable(String.class), isNull());
    }

    @Test
    void registrationIsAuditedAsRequestedBeforeTheLookupAndSucceededAfterTheInsert() {
        // The requested event is written before anything can fail, so an attempt that throws still
        // leaves a trail. Ordering is what makes that true.
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.empty());
        when(deviceRepo.insertDevice(anyLong(), anyLong(), anyString(), nullable(String.class),
                any(), nullable(String.class), nullable(String.class), nullable(Long.class)))
                .thenReturn(DEVICE_ID);
        InOrder order = inOrder(auditLogService, deviceRepo);

        service.registerDevice(registerRequest(), PRINCIPAL);

        order.verify(auditLogService).logSyncEvent(eq(COMPANY_ID), eq(BRANCH_ID), isNull(), isNull(),
                isNull(), isNull(), eq("DEVICE_REGISTRATION_REQUESTED"), anyString(), isNull());
        order.verify(deviceRepo).findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE);
        order.verify(auditLogService).logSyncEvent(eq(COMPANY_ID), eq(BRANCH_ID), isNull(), isNull(),
                eq(DEVICE_ID), isNull(), eq("DEVICE_REGISTRATION_SUCCEEDED"), anyString(), isNull());
    }

    @Test
    void aRepeatRegistrationIsStillAuditedAsSucceededAgainstTheExistingDeviceId() {
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 48)));

        service.registerDevice(registerRequest(), PRINCIPAL);

        verify(auditLogService).logSyncEvent(eq(COMPANY_ID), eq(BRANCH_ID), isNull(), isNull(),
                eq(DEVICE_ID), isNull(), eq("DEVICE_REGISTRATION_SUCCEEDED"), anyString(), isNull());
    }

    @Test
    void theAuditMessageNamesThePrincipalAndTheDeviceCode() {
        // The registered_by column is null (above), so this message is the only record of who
        // registered the device.
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 48)));

        service.registerDevice(registerRequest(), PRINCIPAL);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(auditLogService, Mockito.atLeastOnce()).logSyncEvent(anyLong(), anyLong(),
                nullable(Long.class), nullable(Long.class), nullable(Long.class), nullable(Long.class),
                eq("DEVICE_REGISTRATION_REQUESTED"), message.capture(), nullable(String.class));
        org.junit.jupiter.api.Assertions.assertTrue(message.getValue().contains(PRINCIPAL));
        org.junit.jupiter.api.Assertions.assertTrue(message.getValue().contains(DEVICE_CODE));
    }

    // ---------------------------------------------------------------------
    // heartbeat
    // ---------------------------------------------------------------------

    @Test
    void aHeartbeatFromAnUnregisteredDeviceIsRefused() {
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.empty());

        OfflineSyncException exception = assertThrows(OfflineSyncException.class, () ->
                service.heartbeat(heartbeatRequest(), PRINCIPAL));

        assertEquals("DEVICE_NOT_REGISTERED", exception.getErrorCode());
        verify(deviceRepo, never()).updateHeartbeat(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void aHeartbeatStampsTheDeviceAndReportsServerTime() {
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 48)));

        DeviceHeartbeatResponse response = service.heartbeat(heartbeatRequest(), PRINCIPAL);

        verify(deviceRepo).updateHeartbeat(COMPANY_ID, BRANCH_ID, DEVICE_ID, "1.4.0");
        assertEquals(DEVICE_ID, response.deviceId());
        assertEquals(PosDeviceStatus.ACTIVE, response.status());
        // Server time is what lets a device detect its own clock drift before trading offline.
        assertNotNull(response.serverTime());
    }

    @Test
    void aBlockedDeviceMayStillHeartbeatAndIsToldItIsBlocked() {
        // Deliberate asymmetry with validateDeviceForOfflineSync: heartbeat does not gate on
        // status. That is the useful behaviour — an admin wants to see that a blocked till is
        // still alive, and the till learns of its own blocked status from the reply rather than
        // from a failed sale. Pinned so that adding a status gate here is a conscious change.
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.of(device(PosDeviceStatus.BLOCKED, false, 48)));

        DeviceHeartbeatResponse response = service.heartbeat(heartbeatRequest(), PRINCIPAL);

        assertEquals(PosDeviceStatus.BLOCKED, response.status());
        assertEquals(false, response.allowedOffline());
        verify(deviceRepo).updateHeartbeat(COMPANY_ID, BRANCH_ID, DEVICE_ID, "1.4.0");
    }

    @Test
    void aHeartbeatIsAudited() {
        when(deviceRepo.findByCompanyBranchDeviceCode(COMPANY_ID, BRANCH_ID, DEVICE_CODE))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 48)));

        service.heartbeat(heartbeatRequest(), PRINCIPAL);

        verify(auditLogService).logSyncEvent(eq(COMPANY_ID), eq(BRANCH_ID), isNull(), isNull(),
                eq(DEVICE_ID), isNull(), eq("DEVICE_HEARTBEAT_RECEIVED"), anyString(), isNull());
    }

    // ---------------------------------------------------------------------
    // validateDeviceForOfflineSync — the admission gate
    // ---------------------------------------------------------------------

    @Test
    void anActiveOfflineEnabledDeviceIsAdmitted() {
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 48)));

        assertDoesNotThrow(() ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID));
    }

    @Test
    void anUnknownDeviceIdIsRefused() {
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID)).thenReturn(Optional.empty());

        assertEquals("DEVICE_NOT_REGISTERED", assertThrows(OfflineSyncException.class, () ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID)).getErrorCode());
    }

    @Test
    void aDeviceLookupIsScopedToTheCompanyAndBranch() {
        // The gate reads the device by (company, branch, id), so a device id from another tenant
        // simply is not found rather than being fetched and then checked.
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 48)));

        service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID);

        verify(deviceRepo).findById(COMPANY_ID, BRANCH_ID, DEVICE_ID);
    }

    @Test
    void blockedAndInactiveDevicesAreBothRefusedUnderTheSameCode() {
        // Recorded, not endorsed. PosDeviceStatus has three values and two of them fail here, but
        // they collapse onto one error code. BLOCKED means an admin revoked this till; INACTIVE
        // means it was never activated. The remedies differ — one is a support conversation, the
        // other is a setup step — and the client cannot tell them apart without parsing prose.
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.BLOCKED, true, 48)));
        assertEquals("DEVICE_BLOCKED", assertThrows(OfflineSyncException.class, () ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID)).getErrorCode());

        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.INACTIVE, true, 48)));
        assertEquals("DEVICE_BLOCKED", assertThrows(OfflineSyncException.class, () ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID)).getErrorCode());
    }

    @Test
    void anActiveDeviceWithoutOfflinePermissionIsRefusedWithItsOwnCode() {
        // Distinct from DEVICE_BLOCKED, and rightly so: the till is fine, it simply has not been
        // granted offline trading. The client can surface that as a setting rather than a fault.
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, false, 48)));

        assertEquals("DEVICE_OFFLINE_NOT_ALLOWED", assertThrows(OfflineSyncException.class, () ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID)).getErrorCode());
    }

    @Test
    void statusIsCheckedBeforeTheOfflinePermissionFlag() {
        // A blocked device that also lacks offline permission must report DEVICE_BLOCKED, the more
        // serious of the two: telling an admin their revoked till "needs offline enabled" would
        // send them to change the wrong setting.
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.BLOCKED, false, 48)));

        assertEquals("DEVICE_BLOCKED", assertThrows(OfflineSyncException.class, () ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID)).getErrorCode());
    }

    @Test
    void theOfflineWindowIsNotEnforcedByThisGate() {
        // maxOfflineHours is carried on the device and echoed to the client, but nothing here
        // compares it against how long the device has actually been offline — the service says so
        // in a TODO. A till that has been disconnected for a week is admitted exactly like one
        // that dropped out an hour ago. Pinned so the gap is visible rather than assumed covered.
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.ACTIVE, true, 1)));

        assertDoesNotThrow(() ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID));
    }

    @Test
    void theAdmissionGateWritesNoAuditTrail() {
        // Every refusal here is silent as far as the sync audit log is concerned; the caller is
        // left to record it. Worth knowing when investigating why a till stopped syncing.
        when(deviceRepo.findById(COMPANY_ID, BRANCH_ID, DEVICE_ID))
                .thenReturn(Optional.of(device(PosDeviceStatus.BLOCKED, true, 48)));

        assertThrows(OfflineSyncException.class, () ->
                service.validateDeviceForOfflineSync(COMPANY_ID, BRANCH_ID, DEVICE_ID));

        verify(auditLogService, never()).logSyncEvent(any(), any(), any(), any(), any(), any(),
                anyString(), anyString(), any());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private PosDeviceModel device(PosDeviceStatus status, boolean allowedOffline, int maxOfflineHours) {
        return new PosDeviceModel(
                DEVICE_ID,
                COMPANY_ID,
                BRANCH_ID,
                DEVICE_CODE,
                "Front till",
                PosClientType.REACT_NATIVE_ANDROID,
                "android",
                status,
                allowedOffline,
                maxOfflineHours,
                "1.3.0",
                Instant.parse("2026-09-12T06:00:00Z"),
                null,
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-09-12T06:00:00Z"));
    }

    private RegisterPosDeviceRequest registerRequest() {
        return new RegisterPosDeviceRequest(
                COMPANY_ID,
                BRANCH_ID,
                DEVICE_CODE,
                "Front till",
                PosClientType.REACT_NATIVE_ANDROID,
                "android",
                "1.4.0");
    }

    private DeviceHeartbeatRequest heartbeatRequest() {
        return new DeviceHeartbeatRequest(COMPANY_ID, BRANCH_ID, DEVICE_CODE, "1.4.0");
    }
}
