package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Client;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.Request.CreateClientRequest;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.client.ClientService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import java.security.Principal;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@Validated
@RequestMapping("/Client")
public class ClientController {

    private final ClientService clientService;
    private final DbCompany dbCompany;
    private final AuthorizationService authorizationService;

    public ClientController(ClientService clientService,
                            DbCompany dbCompany,
                            AuthorizationService authorizationService) {
        this.clientService = clientService;
        this.dbCompany = dbCompany;
        this.authorizationService = authorizationService;
    }

    @GetMapping(path = "/{companyId}/getClientByPhone/{phone}/{bid}")
    public ResponseEntity<ArrayList<Client>> getClientByPhone(
            @PathVariable("phone") String phone,
            @PathVariable("companyId") @Positive int companyId,
            @PathVariable("bid") @PositiveOrZero int bid,
            Principal principal
    ) {
        List<Integer> readableBranchIds = resolveReadableBranchIds(principal.getName(), companyId, bid);
        ResponseEntity<ArrayList<Client>> response =
                clientService.getClientByPhone(companyId, phone, readableBranchIds);
        return ResponseEntity.ok(response.getBody() == null ? new ArrayList<>() : response.getBody());
    }

    @GetMapping(path = "/{companyId}/getLatestClients/{max}/{bid}")
    public ArrayList<Client> getLastClients(
            @PathVariable("max") @Positive int max,
            @PathVariable("companyId") @Positive int companyId,
            @PathVariable("bid") @PositiveOrZero int bid,
            Principal principal
    ) {
        List<Integer> readableBranchIds = resolveReadableBranchIds(principal.getName(), companyId, bid);
        return clientService.getLatestClients(companyId, max, readableBranchIds);
    }

    @GetMapping(path = "/{companyId}/getClientsByName/{name}/{bid}")
    public ResponseEntity<ArrayList<Client>> getClientsByName(
            @PathVariable("name") String name,
            @PathVariable("companyId") @Positive int companyId,
            @PathVariable("bid") @PositiveOrZero int bid,
            Principal principal
    ) {
        List<Integer> readableBranchIds = resolveReadableBranchIds(principal.getName(), companyId, bid);
        ResponseEntity<ArrayList<Client>> response =
                clientService.getClientsByName(companyId, name, readableBranchIds);
        return ResponseEntity.ok(response.getBody() == null ? new ArrayList<>() : response.getBody());
    }

    @GetMapping(path = "/{companyId}/getClientsById/{cid}/{bid}")
    public Client getClientsById(
            @PathVariable("cid") @Positive int clientId,
            @PathVariable("companyId") @Positive int companyId,
            @PathVariable("bid") @PositiveOrZero int bid,
            Principal principal
    ) {
        for (int readableBranchId : resolveReadableBranchIds(principal.getName(), companyId, bid)) {
            Client client = clientService.getClientById(companyId, readableBranchId, clientId);
            if (client != null) {
                return client;
            }
        }
        return null;
    }

    @GetMapping(path = "/{companyId}/{bid}/getCurrentYearClients")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "clients-management",
            capability = "clients.account.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public HashMap<String, ArrayList<String>> getClientsByYear(
            @PathVariable("companyId") @Positive int companyId,
            @PathVariable("bid") @PositiveOrZero int bid,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                bid > 0 ? bid : null,
                "clients.account.read"
        );
        return clientService.getClientsByYear(companyId, bid);
    }

    @PutMapping("/{companyId}/{clientId}/status/{archived}")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "clients-management",
            capability = "clients.account.archive",
            dataScope = EndpointOwnership.DataScope.COMPANY
    )
    public ResponseEntity<Map<String, String>> setClientStatus(
            @PathVariable("companyId") @Positive int companyId,
            @PathVariable("clientId") @Positive int clientId,
            @PathVariable("archived") boolean archived,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                null,
                "clients.account.archive"
        );
        return ResponseEntity.ok(clientService.setClientStatus(companyId, clientId, archived, principal.getName()));
    }

    @PostMapping("/{companyId}/AddClient")
    public ResponseEntity<Map<String, String>> newUser(
            @Valid @RequestBody CreateClientRequest body,
            @PathVariable("companyId") @Positive int companyId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                body.getBranchId() > 0 ? body.getBranchId() : null,
                "clients.account.create"
        );
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(clientService.addClient(companyId, body));
    }

    private List<Integer> resolveReadableBranchIds(String authenticatedName, int companyId, int requestedBranchId) {
        Company company = dbCompany.getCompanyById(companyId);
        if (company == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TENANT_NOT_FOUND", "Tenant company not found");
        }

        ArrayList<Branch> companyBranches = company.getBranchList();
        List<Branch> candidates = companyBranches == null ? List.of() : companyBranches.stream()
                .filter(branch -> requestedBranchId == 0 || branch.getBranchID() == requestedBranchId)
                .toList();

        if (requestedBranchId > 0 && candidates.isEmpty()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "BRANCH_ACCESS_DENIED",
                    "Branch does not belong to the requested tenant"
            );
        }

        List<Integer> readableBranchIds = new ArrayList<>();
        for (Branch branch : candidates) {
            if (authorizationService.hasAuthenticatedCapability(
                    authenticatedName,
                    companyId,
                    branch.getBranchID(),
                    "clients.account.read"
            )) {
                readableBranchIds.add(branch.getBranchID());
            }
        }

        if (readableBranchIds.isEmpty()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "CAPABILITY_DENIED",
                    "Missing required capability: clients.account.read"
            );
        }

        return List.copyOf(readableBranchIds);
    }
}
