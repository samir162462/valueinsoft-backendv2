package com.example.valueinsoftbackend.pos.offline.service;

import com.example.valueinsoftbackend.Model.Configuration.ResolvedCapabilityConfig;
import com.example.valueinsoftbackend.Service.LegacyInventoryBackfillService;
import com.example.valueinsoftbackend.Service.security.AuthenticatedEffectiveConfigurationService;
import com.example.valueinsoftbackend.pos.offline.config.OfflinePosProperties;
import com.example.valueinsoftbackend.pos.offline.dto.response.BootstrapDataResponse;
import com.example.valueinsoftbackend.pos.offline.dto.response.BootstrapPage;
import com.example.valueinsoftbackend.pos.offline.dto.response.OfflineBootstrapCashierPermissionItem;
import com.example.valueinsoftbackend.pos.offline.dto.response.OfflineBootstrapPosSettingItem;
import com.example.valueinsoftbackend.pos.offline.exception.OfflineSyncException;
import com.example.valueinsoftbackend.pos.offline.model.BootstrapVersionModel;
import com.example.valueinsoftbackend.pos.offline.repository.BootstrapDataRepository;
import com.example.valueinsoftbackend.pos.offline.repository.BootstrapVersionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The catalogue a POS device caches before it goes offline.
 *
 * <p>Everything a disconnected till knows about prices, taxes, discounts and its own permissions
 * comes through this one method, so the tests are weighted towards what the device is told rather
 * than how the query is shaped. Three behaviours carry most of it.
 *
 * <p>The page-size clamp silently corrects rather than rejects, in both directions, and the
 * "client is already current" short-circuit must not fire mid-pagination or a device would never
 * finish downloading a large catalogue.
 *
 * <p>The one to read carefully is {@link #cashierPermissionsFailOpenWhenTheCapabilityLookupThrows}.
 * The permission payload is produced inside a {@code catch (Exception)} that returns a hardcoded
 * grant, so an outage in the capability service is reported to the till as permission granted.
 */
class BootstrapDataServiceTest {

    private static final long COMPANY_ID = 7L;
    private static final long BRANCH_ID = 3L;
    private static final String PRINCIPAL = "amina : Cashier";

    private BootstrapVersionRepository versionRepo;
    private BootstrapDataRepository dataRepo;
    private OfflinePosProperties props;
    private AuditLogService auditLogService;
    private AuthenticatedEffectiveConfigurationService authConfigService;
    private LegacyInventoryBackfillService legacyInventoryBackfillService;
    private BootstrapDataService service;

    @BeforeEach
    void setUp() {
        versionRepo = Mockito.mock(BootstrapVersionRepository.class);
        dataRepo = Mockito.mock(BootstrapDataRepository.class);
        auditLogService = Mockito.mock(AuditLogService.class);
        authConfigService = Mockito.mock(AuthenticatedEffectiveConfigurationService.class);
        legacyInventoryBackfillService = Mockito.mock(LegacyInventoryBackfillService.class);

        // Real properties: a bare mock would report every limit as 0 and clamp all pages to 1.
        props = new OfflinePosProperties();

        service = new BootstrapDataService(versionRepo, dataRepo, props, auditLogService,
                authConfigService, legacyInventoryBackfillService);

        when(versionRepo.findVersion(eq(COMPANY_ID), eq(BRANCH_ID), anyString()))
                .thenReturn(Optional.of(version(5L, "abc123")));
        when(dataRepo.findProducts(anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(new BootstrapPage<>(List.of(), false, null, null));
        when(dataRepo.findPrices(anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(new BootstrapPage<>(List.of(), false, null, null));
    }

    // ---------------------------------------------------------------------
    // Page size
    // ---------------------------------------------------------------------

    @Test
    void anAbsentPageSizeDefaultsToTheConfiguredMaximum() {
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);

        verify(dataRepo).findProducts(COMPANY_ID, BRANCH_ID, 0L, props.getMaxBootstrapPageSize());
    }

    @Test
    void anOversizedPageRequestIsClampedDownRatherThanRejected() {
        // A device asking for more than the server will give gets the maximum, not an error. That
        // is the right call for a till mid-setup: it should still receive a catalogue.
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null,
                props.getMaxBootstrapPageSize() + 5000, PRINCIPAL);

        verify(dataRepo).findProducts(COMPANY_ID, BRANCH_ID, 0L, props.getMaxBootstrapPageSize());
    }

    @Test
    void aZeroOrNegativePageRequestIsClampedUpToOne() {
        // Math.max(1, ...) after the min. Without it a size of 0 would page forever, returning
        // nothing and never advancing the cursor.
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, 0, PRINCIPAL);
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, -20, PRINCIPAL);

        verify(dataRepo, Mockito.times(2)).findProducts(COMPANY_ID, BRANCH_ID, 0L, 1);
    }

    @Test
    void aPageSizeInsideTheLimitIsHonoured() {
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, 25, PRINCIPAL);

        verify(dataRepo).findProducts(COMPANY_ID, BRANCH_ID, 0L, 25);
    }

    // ---------------------------------------------------------------------
    // Data type and cursor parsing
    // ---------------------------------------------------------------------

    @Test
    void theDataTypeIsCaseInsensitiveAndTrimmed() {
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "  products  ", null, null, null, PRINCIPAL);

        verify(dataRepo).findProducts(anyLong(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void anUnknownOrNullDataTypeIsRefused() {
        assertEquals("UNSUPPORTED_BOOTSTRAP_DATA_TYPE", assertThrows(OfflineSyncException.class, () ->
                service.getBootstrapData(COMPANY_ID, BRANCH_ID, "CUSTOMERS", null, null, null, PRINCIPAL))
                .getErrorCode());
        assertEquals("UNSUPPORTED_BOOTSTRAP_DATA_TYPE", assertThrows(OfflineSyncException.class, () ->
                service.getBootstrapData(COMPANY_ID, BRANCH_ID, null, null, null, null, PRINCIPAL))
                .getErrorCode());
    }

    @Test
    void anAbsentCursorStartsFromTheBeginning() {
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, "   ", null, PRINCIPAL);

        verify(dataRepo).findProducts(COMPANY_ID, BRANCH_ID, 0L, props.getMaxBootstrapPageSize());
    }

    @Test
    void aNumericCursorIsPassedThroughAsTheAfterId() {
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, "4400", null, PRINCIPAL);

        verify(dataRepo).findProducts(COMPANY_ID, BRANCH_ID, 4400L, props.getMaxBootstrapPageSize());
    }

    @Test
    void aMalformedOrNegativeCursorIsRefused() {
        // A negative after-id would silently re-send rows the device already has; refusing is
        // better than quietly restarting the page.
        assertEquals("INVALID_BOOTSTRAP_CURSOR", assertThrows(OfflineSyncException.class, () ->
                service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, "abc", null, PRINCIPAL))
                .getErrorCode());
        assertEquals("INVALID_BOOTSTRAP_CURSOR", assertThrows(OfflineSyncException.class, () ->
                service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, "-1", null, PRINCIPAL))
                .getErrorCode());
    }

    // ---------------------------------------------------------------------
    // The "already current" short circuit
    // ---------------------------------------------------------------------

    @Test
    void aClientOnTheLatestVersionIsSentNoRows() {
        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "PRODUCTS", 5L, null, null, PRINCIPAL);

        assertTrue(response.data().isEmpty());
        assertFalse(response.hasMore());
        assertEquals(5L, response.versionNo());
        assertEquals("abc123", response.checksum());
        verify(dataRepo, never()).findProducts(anyLong(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void aClientAheadOfTheServerIsAlsoTreatedAsCurrent() {
        // The comparison is >=, so a device holding a version the server has since rolled back
        // is left alone rather than being handed older data.
        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "PRODUCTS", 9L, null, null, PRINCIPAL);

        assertTrue(response.data().isEmpty());
        verify(dataRepo, never()).findProducts(anyLong(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void theShortCircuitDoesNotFireMidPagination() {
        // Load-bearing: the check is version-current AND cursor-at-zero. Without the cursor
        // condition, a device paging through a large catalogue would be cut off after page one,
        // because its version already matches the version it is downloading.
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", 5L, "4400", null, PRINCIPAL);

        verify(dataRepo).findProducts(COMPANY_ID, BRANCH_ID, 4400L, props.getMaxBootstrapPageSize());
    }

    @Test
    void aClientBehindTheServerIsSentData() {
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", 4L, null, null, PRINCIPAL);

        verify(dataRepo).findProducts(anyLong(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void aDataTypeWithNoVersionRowReportsVersionZeroAndNoChecksum() {
        when(versionRepo.findVersion(COMPANY_ID, BRANCH_ID, "PRODUCTS")).thenReturn(Optional.empty());

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);

        assertEquals(0L, response.versionNo());
        assertNull(response.checksum());
    }

    // ---------------------------------------------------------------------
    // The backfill side effect
    // ---------------------------------------------------------------------

    @Test
    void readingProductsOrPricesTriggersTheLegacyInventoryBackfill() {
        // Recorded, not endorsed: a read endpoint performs a write. It is presumably here so a
        // tenant that predates branch-level inventory gets rows created on first sync, but it
        // means a device polling for a catalogue mutates the database as a side effect.
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRICES", null, null, null, PRINCIPAL);

        verify(legacyInventoryBackfillService, Mockito.times(2))
                .backfillBranchProducts((int) COMPANY_ID, (int) BRANCH_ID);
    }

    @Test
    void theOtherDataTypesDoNotTriggerTheBackfill() {
        when(dataRepo.findTaxes(COMPANY_ID)).thenReturn(List.of());

        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "TAXES", null, null, null, PRINCIPAL);

        verify(legacyInventoryBackfillService, never()).backfillBranchProducts(anyInt(), anyInt());
    }

    @Test
    void anUpToDateClientDoesNotTriggerTheBackfillEither() {
        // The short circuit returns before the backfill, so a fleet of current devices polling
        // for products does not repeatedly re-run it.
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", 5L, null, null, PRINCIPAL);

        verify(legacyInventoryBackfillService, never()).backfillBranchProducts(anyInt(), anyInt());
    }

    // ---------------------------------------------------------------------
    // Static (unpaginated) data types
    // ---------------------------------------------------------------------

    @Test
    void theStaticDataTypesAreNeverPaginatedWhateverPageSizeIsAsked() {
        // Recorded, not endorsed. Five of the seven types are wrapped by staticPage, which
        // hardcodes hasMore=false and nextCursor=null and ignores pageSize entirely. The clamp
        // computed above therefore does nothing for them: a company with thousands of discounts
        // receives all of them in a single response no matter what the device requested.
        when(dataRepo.findDiscounts(COMPANY_ID, BRANCH_ID)).thenReturn(List.of());

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "DISCOUNTS", null, null, 1, PRINCIPAL);

        assertFalse(response.hasMore());
        assertNull(response.nextCursor());
        verify(dataRepo).findDiscounts(COMPANY_ID, BRANCH_ID);
    }

    @Test
    void aPaginatedTypeForwardsHasMoreAndTheNextCursor() {
        when(dataRepo.findProducts(anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(new BootstrapPage<>(List.of(), true, "4401", Instant.parse("2026-09-01T00:00:00Z")));

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);

        assertTrue(response.hasMore());
        assertEquals("4401", response.nextCursor());
    }

    @Test
    void thePageTimestampWinsOverTheVersionTimestampWhenPresent() {
        when(dataRepo.findProducts(anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(new BootstrapPage<>(List.of(), false, null, Instant.parse("2026-09-10T00:00:00Z")));

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);

        assertEquals(Instant.parse("2026-09-10T00:00:00Z"), response.lastUpdatedAt());
    }

    @Test
    void theVersionTimestampIsTheFallbackWhenThePageHasNone() {
        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);

        assertEquals(Instant.parse("2026-09-01T12:00:00Z"), response.lastUpdatedAt());
    }

    // ---------------------------------------------------------------------
    // POS settings
    // ---------------------------------------------------------------------

    @Test
    void posSettingsCombineServerConfigurationWithStoredRows() {
        when(dataRepo.findPosSettings(COMPANY_ID, BRANCH_ID))
                .thenReturn(List.of(new OfflineBootstrapPosSettingItem("receiptFooter", "Thank you")));

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "POS_SETTINGS", null, null, null, PRINCIPAL);

        List<String> keys = response.data().stream()
                .map(item -> ((OfflineBootstrapPosSettingItem) item).key())
                .toList();
        assertTrue(keys.contains("allowOfflineSales"));
        assertTrue(keys.contains("maxOrdersPerBatch"));
        assertTrue(keys.contains("maxItemsPerOrder"));
        assertTrue(keys.contains("maxOfflineHoursDefault"));
        assertTrue(keys.contains("receiptFooter"));
    }

    @Test
    void aStoredSettingDoesNotOverrideTheServerConfiguredOneItDuplicatesIt() {
        // Recorded, not endorsed. The five configured settings are added first and the stored rows
        // appended, with no key reconciliation — so a stored row sharing a key produces two
        // entries with the same key and different values. Which one the device honours depends on
        // how its own parser folds the list, which is not something this response should leave
        // open.
        when(dataRepo.findPosSettings(COMPANY_ID, BRANCH_ID))
                .thenReturn(List.of(new OfflineBootstrapPosSettingItem("allowOfflineSales", false)));

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "POS_SETTINGS", null, null, null, PRINCIPAL);

        long allowOfflineSalesEntries = response.data().stream()
                .map(item -> ((OfflineBootstrapPosSettingItem) item).key())
                .filter("allowOfflineSales"::equals)
                .count();
        assertEquals(2, allowOfflineSalesEntries,
                "the configured value and the stored value both reach the device");
    }

    @Test
    void theStockPolicySettingIsAHardcodedLiteral() {
        // Not read from configuration or from the database — every tenant is told WARN. Pinned so
        // that making it configurable is a visible change rather than a surprise.
        when(dataRepo.findPosSettings(COMPANY_ID, BRANCH_ID)).thenReturn(List.of());

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "POS_SETTINGS", null, null, null, PRINCIPAL);

        Object stockPolicy = response.data().stream()
                .map(item -> (OfflineBootstrapPosSettingItem) item)
                .filter(item -> "stockPolicy".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .value();
        assertEquals("WARN", stockPolicy);
    }

    // ---------------------------------------------------------------------
    // Cashier permissions
    // ---------------------------------------------------------------------

    @Test
    void onlyPosCapabilitiesAreSentToTheDevice() {
        when(authConfigService.getEffectiveCapabilitiesForAuthenticatedUser(
                PRINCIPAL, (int) COMPANY_ID, (int) BRANCH_ID))
                .thenReturn(capabilities(
                        capability("pos.sale.create", "allow"),
                        capability("finance.entry.edit", "allow"),
                        capability("pos.offline.sync", "deny")));

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "CASHIER_PERMISSIONS", null, null, null, PRINCIPAL);

        List<String> keys = response.data().stream()
                .map(item -> ((OfflineBootstrapCashierPermissionItem) item).capabilityKey())
                .toList();
        assertEquals(List.of("pos.sale.create", "pos.offline.sync"), keys);
    }

    @Test
    void onlyAnAllowGrantModeCountsAsPermitted() {
        when(authConfigService.getEffectiveCapabilitiesForAuthenticatedUser(
                anyString(), anyInt(), anyInt()))
                .thenReturn(capabilities(
                        capability("pos.a", "ALLOW"),
                        capability("pos.b", "deny"),
                        capability("pos.c", "inherit")));

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "CASHIER_PERMISSIONS", null, null, null, PRINCIPAL);

        List<OfflineBootstrapCashierPermissionItem> items = response.data().stream()
                .map(item -> (OfflineBootstrapCashierPermissionItem) item)
                .toList();
        // Case-insensitive on "allow"; everything else is a denial, including modes this code
        // does not know about, which is the safe direction.
        assertTrue(items.get(0).allowed());
        assertFalse(items.get(1).allowed());
        assertFalse(items.get(2).allowed());
    }

    @Test
    void cashierPermissionsFailOpenWhenTheCapabilityLookupThrows() {
        // Recorded, not endorsed, and the most consequential thing in this class. The real lookup
        // is wrapped in `catch (Exception)`, and the fallback is a literal list that GRANTS
        // pos.offline.sync. So a capability service that is down, a principal that cannot be
        // resolved, or a tenant mismatch all produce the same answer as a genuine grant — the
        // device is told it may sync offline, and the only trace is a log line.
        //
        // The blast radius is limited by the server re-checking authority when the batch is
        // actually uploaded, so this is a misleading client payload rather than an open door. But
        // a permissions response assembled in a catch block should fail closed, and an outage
        // should not be indistinguishable from a grant.
        when(authConfigService.getEffectiveCapabilitiesForAuthenticatedUser(
                anyString(), anyInt(), anyInt()))
                .thenThrow(new IllegalStateException("capability service unavailable"));

        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "CASHIER_PERMISSIONS", null, null, null, PRINCIPAL);

        List<OfflineBootstrapCashierPermissionItem> items = response.data().stream()
                .map(item -> (OfflineBootstrapCashierPermissionItem) item)
                .toList();
        assertEquals(2, items.size());
        assertEquals("pos.offline.sync", items.get(0).capabilityKey());
        assertTrue(items.get(0).allowed(), "the fallback grants offline sync rather than denying it");
        assertEquals("pos.offline.retry", items.get(1).capabilityKey());
        assertFalse(items.get(1).allowed());
    }

    @Test
    void theCapabilityLookupIsScopedToTheRequestedCompanyAndBranch() {
        when(authConfigService.getEffectiveCapabilitiesForAuthenticatedUser(
                anyString(), anyInt(), anyInt())).thenReturn(capabilities());

        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "CASHIER_PERMISSIONS", null, null, null, PRINCIPAL);

        verify(authConfigService).getEffectiveCapabilitiesForAuthenticatedUser(
                PRINCIPAL, (int) COMPANY_ID, (int) BRANCH_ID);
    }

    // ---------------------------------------------------------------------
    // Audit
    // ---------------------------------------------------------------------

    @Test
    void aServedBootstrapRequestIsAudited() {
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);

        verify(auditLogService).logSyncEvent(eq(COMPANY_ID), eq(BRANCH_ID), isNull(), isNull(),
                isNull(), isNull(), eq("BOOTSTRAP_DATA_VIEWED"), anyString(), isNull());
    }

    @Test
    void anUpToDateResponseIsNotAudited() {
        // The short circuit returns before the audit call, so the log records catalogue transfers
        // rather than every poll. Worth knowing when reading the audit trail: absence of an event
        // means "nothing was sent", not "nothing was asked".
        service.getBootstrapData(COMPANY_ID, BRANCH_ID, "PRODUCTS", 5L, null, null, PRINCIPAL);

        verify(auditLogService, never()).logSyncEvent(any(), any(), any(), any(), any(), any(),
                anyString(), anyString(), any());
    }

    @Test
    void theResponseEchoesTheRequestedScopeAndStampsServerTime() {
        BootstrapDataResponse response = service.getBootstrapData(
                COMPANY_ID, BRANCH_ID, "PRODUCTS", null, null, null, PRINCIPAL);

        assertEquals(COMPANY_ID, response.companyId());
        assertEquals(BRANCH_ID, response.branchId());
        assertEquals("PRODUCTS", response.dataType());
        // Server time lets the till measure its own clock drift before it starts trading offline.
        assertNotNull(response.serverTime());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private BootstrapVersionModel version(long versionNo, String checksum) {
        return new BootstrapVersionModel(
                1L,
                COMPANY_ID,
                BRANCH_ID,
                "PRODUCTS",
                versionNo,
                checksum,
                Instant.parse("2026-09-01T12:00:00Z"),
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-09-01T12:00:00Z"));
    }

    private ArrayList<ResolvedCapabilityConfig> capabilities(ResolvedCapabilityConfig... configs) {
        ArrayList<ResolvedCapabilityConfig> list = new ArrayList<>();
        for (ResolvedCapabilityConfig config : configs) {
            list.add(config);
        }
        return list;
    }

    private ResolvedCapabilityConfig capability(String capabilityKey, String grantMode) {
        ResolvedCapabilityConfig config = new ResolvedCapabilityConfig();
        config.setCapabilityKey(capabilityKey);
        config.setGrantMode(grantMode);
        return config;
    }
}
