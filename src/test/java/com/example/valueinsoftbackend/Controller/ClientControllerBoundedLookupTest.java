package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Client;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Service.client.ClientService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.security.Principal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClientControllerBoundedLookupTest {

    @Test
    void nameLookupDelegatesOnceWithEveryReadableBranch() {
        ClientService service = mock(ClientService.class);
        DbCompany companies = mock(DbCompany.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        ClientController controller = new ClientController(service, companies, authorization);
        Company company = new Company(
                7, "Company", null, null, 0, null, null,
                new ArrayList<>(List.of(branch(11), branch(12))));
        when(companies.getCompanyById(7)).thenReturn(company);
        when(authorization.hasAuthenticatedCapability(
                "owner", 7, 11, "clients.account.read")).thenReturn(true);
        when(authorization.hasAuthenticatedCapability(
                "owner", 7, 12, "clients.account.read")).thenReturn(true);
        ArrayList<Client> expectedBody = new ArrayList<>();
        ResponseEntity<ArrayList<Client>> expected = ResponseEntity.ok(expectedBody);
        when(service.getClientsByName(7, "alice", List.of(11, 12))).thenReturn(expected);
        Principal principal = () -> "owner";

        ResponseEntity<ArrayList<Client>> actual =
                controller.getClientsByName("alice", 7, 0, principal);

        assertSame(expectedBody, actual.getBody());
        verify(service).getClientsByName(7, "alice", List.of(11, 12));
    }

    private Branch branch(int id) {
        return new Branch(id, 7, "Branch " + id, null, null);
    }
}
