package com.example.valueinsoftbackend.Controller.posController;

import com.example.valueinsoftbackend.Model.Response.ShiftPageResponse;
import com.example.valueinsoftbackend.Service.ShiftService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;

import java.security.Principal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShiftControllerV2Test {

    @Test
    void pageEndpointAuthorizesTheRequestedBranchBeforeQuerying() {
        ShiftService service = mock(ShiftService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        ShiftController controller = new ShiftController(service, authorization);
        ShiftPageResponse expected = new ShiftPageResponse(List.of(), null, false, 50);
        when(service.getBranchShiftsPage(7, 11, 500, 50, null)).thenReturn(expected);
        Principal principal = () -> "owner";

        ShiftPageResponse actual = controller.getBranchShiftsPage(
                7, 11, 500, 50, null, principal).getBody();

        assertSame(expected, actual);
        verify(authorization).assertAuthenticatedCapability(
                "owner", 7, 11, "pos.shift.read");
        verify(service).getBranchShiftsPage(7, 11, 500, 50, null);
    }

    @Test
    void exactShiftLookupAuthorizesBranchAndUsesTheBoundedPageContract() {
        ShiftService service = mock(ShiftService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        ShiftController controller = new ShiftController(service, authorization);
        ShiftPageResponse expected = new ShiftPageResponse(List.of(), null, false, 1);
        when(service.getBranchShiftsPage(7, 11, null, 1, 900)).thenReturn(expected);
        Principal principal = () -> "owner";

        ShiftPageResponse actual = controller.getBranchShiftsPage(
                7, 11, null, 1, 900, principal).getBody();

        assertSame(expected, actual);
        verify(authorization).assertAuthenticatedCapability(
                "owner", 7, 11, "pos.shift.read");
        verify(service).getBranchShiftsPage(7, 11, null, 1, 900);
    }
}
