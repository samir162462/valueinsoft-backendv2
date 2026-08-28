package com.example.valueinsoftbackend.Service.client;

import com.example.valueinsoftbackend.DatabaseRequests.DbClient;
import com.example.valueinsoftbackend.Model.Client;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ClientServiceBoundedLookupTest {

    @Test
    void latestLookupClampsToFiftyAcrossAllAllowedBranches() {
        DbClient repository = mock(DbClient.class);
        ClientService service = new ClientService(repository);
        List<Integer> branches = List.of(11, 12);

        service.getLatestClients(7, 9_999, branches);

        verify(repository).getLatestClients(7, 50, branches);
    }

    @Test
    void oneCharacterNameDoesNotReachTheDatabase() {
        DbClient repository = mock(DbClient.class);
        ClientService service = new ClientService(repository);

        ResponseEntity<ArrayList<Client>> response =
                service.getClientsByName(7, " a ", List.of(11, 12));

        assertTrue(response.getBody().isEmpty());
        verifyNoInteractions(repository);
    }

    @Test
    void normalizedNameLookupUsesTheGlobalFiftyRowLimit() {
        DbClient repository = mock(DbClient.class);
        ClientService service = new ClientService(repository);
        List<Integer> branches = List.of(11, 12);

        service.getClientsByName(7, " alice ", branches);

        verify(repository).getClientByPhoneNumberOrName(
                7, null, "alice", null, null, branches, 50);
    }
}
