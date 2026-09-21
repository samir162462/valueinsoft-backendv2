package com.example.valueinsoftbackend.Controller.posController;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbSlotsFixArea;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Service.FixAreaService;
import com.example.valueinsoftbackend.Service.security.AuthenticatedEffectiveConfigurationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SlotsFixAreaSearchScopeTest {
    private final AuthenticatedEffectiveConfigurationService contexts = mock(AuthenticatedEffectiveConfigurationService.class);
    private final AuthenticatedEffectiveConfigurationService.ResolvedTenantContext context =
            mock(AuthenticatedEffectiveConfigurationService.ResolvedTenantContext.class);
    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SlotsFixAreaController controller = new SlotsFixAreaController(
            new FixAreaService(new DbSlotsFixArea(jdbc)), authorization, contexts);

    private void configure(boolean owner, Integer branch) {
        when(contexts.resolveTenantContextForAuthenticatedUser("sam", 7, null)).thenReturn(context);
        when(context.getActiveBranchId()).thenReturn(branch);
        when(context.isCompanyOwner()).thenReturn(owner);
    }

    @Test
    void staffSearchRestrictsBothTicketIdAndImeiMatchesBeforeLimit() {
        configure(false, 3);
        controller.searchFixSlots(7, " 4400 ", () -> "sam");
        verify(authorization).assertAuthenticatedCapability("sam", 7, 3, "pos.repair.read");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), eq("4400"), eq("%4400%"), eq(3));
        assertTrue(sql.getValue().contains("WHERE (CAST(fa.\"faId\" AS TEXT) = ? OR fa.imei LIKE ?) AND fa.\"branchId\" = ? ORDER BY"));
    }

    @Test
    void recordedCompanyOwnerKeepsCompanyWideSearch() {
        configure(true, 3);
        controller.searchFixSlots(7, "4400", () -> "sam");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), eq("4400"), eq("%4400%"));
        assertFalse(sql.getValue().contains("AND fa.\"branchId\" = ?"));
        verify(authorization).assertAuthenticatedCapability("sam", 7, 3, "pos.repair.read");
    }

    @Test
    void staffWithoutBranchCannotFallBackToCompanyWideSearch() {
        configure(false, null);
        assertThrows(ApiException.class, () -> controller.searchFixSlots(7, "4400", () -> "sam"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void deniedCapabilityPreventsQuery() {
        configure(false, 3);
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "Denied"))
                .when(authorization).assertAuthenticatedCapability("sam", 7, 3, "pos.repair.read");
        assertThrows(ApiException.class, () -> controller.searchFixSlots(7, "4400", () -> "sam"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void foreignTenantCannotReachQuery() {
        when(contexts.resolveTenantContextForAuthenticatedUser("sam", 7, null))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "TENANT_ACCESS_DENIED", "Denied"));
        assertThrows(ApiException.class, () -> controller.searchFixSlots(7, "4400", () -> "sam"));
        verifyNoInteractions(authorization, jdbc);
    }
}
