package com.example.valueinsoftbackend;

import com.example.valueinsoftbackend.Controller.BranchController;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import com.example.valueinsoftbackend.Service.branch.BranchService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BranchStatusScopeTest {
    private final BranchService branches = mock(BranchService.class);
    private final SubscriptionService subscriptions = mock(SubscriptionService.class);
    private final AuthorizationService auth = mock(AuthorizationService.class);
    private final BranchController controller = new BranchController(null, branches, subscriptions, auth, null, null);

    private void setup() {
        Branch branch = mock(Branch.class);
        when(branch.getBranchOfCompanyId()).thenReturn(1);
        when(branches.getBranchById(2)).thenReturn(branch);
    }

    @Test
    void checkoutReceivesOnlyStatusFields() {
        setup();
        when(subscriptions.isActive(2)).thenReturn(Map.of("active", false, "tenantStatus", "suspended", "invoice", 50));
        var result = controller.isActiveBranch(2, () -> "cashier");
        verify(auth).assertAuthenticatedCapability("cashier", 1, 2, "pos.sale.create");
        assertEquals(Map.of("active", false, "tenantStatus", "suspended"), result.getBody());
    }

    @Test
    void rejectedBranchCannotAccessSubscription() {
        setup();
        doThrow(SecurityException.class).when(auth).assertAuthenticatedCapability("outsider", 1, 2, "pos.sale.create");
        assertThrows(SecurityException.class, () -> controller.isActiveBranch(2, () -> "outsider"));
        verifyNoInteractions(subscriptions);
    }
}
