package com.example.valueinsoftbackend.Service.client;

import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.DatabaseRequests.DbClient;
import com.example.valueinsoftbackend.Model.Client;
import com.example.valueinsoftbackend.Model.Request.CreateClientRequest;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@Slf4j
public class ClientService {

    private static final int MAX_CLIENT_LOOKUP_ROWS = 50;
    private final DbClient dbClient;

    public ClientService(DbClient dbClient) {
        this.dbClient = dbClient;
    }

    public ResponseEntity<ArrayList<Client>> getClientByPhone(int companyId, String phone, int branchId) {
        return getClientByPhone(companyId, phone, branchId == 0 ? null : List.of(branchId));
    }

    public ResponseEntity<ArrayList<Client>> getClientByPhone(
            int companyId, String phone, List<Integer> branchIds) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        return dbClient.getClientByPhoneNumberOrName(
                companyId, phone.trim(), null, null, null, branchIds, MAX_CLIENT_LOOKUP_ROWS);
    }

    public ArrayList<Client> getLatestClients(int companyId, int max, int branchId) {
        return getLatestClients(companyId, max, branchId == 0 ? null : List.of(branchId));
    }

    public ArrayList<Client> getLatestClients(int companyId, int max, List<Integer> branchIds) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        return dbClient.getLatestClients(companyId, Math.min(max, MAX_CLIENT_LOOKUP_ROWS), branchIds);
    }

    public ResponseEntity<ArrayList<Client>> getClientsByName(int companyId, String name, int branchId) {
        return getClientsByName(companyId, name, branchId == 0 ? null : List.of(branchId));
    }

    public ResponseEntity<ArrayList<Client>> getClientsByName(
            int companyId, String name, List<Integer> branchIds) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String normalizedName = name == null ? "" : name.trim();
        if (normalizedName.length() < 2) {
            return ResponseEntity.ok(new ArrayList<>());
        }
        return dbClient.getClientByPhoneNumberOrName(
                companyId, null, normalizedName, null, null, branchIds, MAX_CLIENT_LOOKUP_ROWS);
    }

    public Client getClientById(int companyId, int branchId, int clientId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        return dbClient.getClientById(companyId, branchId, clientId);
    }

    public HashMap<String, ArrayList<String>> getClientsByYear(int companyId, int branchId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        return dbClient.getClientsByYear(companyId, branchId);
    }

    /**
     * Archive (never hard-delete) a client. Archived clients keep their
     * history but can no longer be selected for new trade-in receipts or
     * payments.
     */
    public Map<String, String> setClientStatus(int companyId, int clientId, boolean archived, String actorName) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(clientId, "clientId");
        int updated = dbClient.updateClientStatus(companyId, clientId, archived ? "ARCHIVED" : "ACTIVE", actorName);
        Map<String, String> response = new HashMap<>();
        response.put("title", updated == 1
                ? (archived ? "client archived" : "client restored")
                : "client not found");
        response.put("updated", String.valueOf(updated == 1));
        log.info("Client {} for company {} set to {} by {} (rows {})", clientId, companyId,
                archived ? "ARCHIVED" : "ACTIVE", actorName, updated);
        return response;
    }

    public Map<String, String> addClient(int companyId, CreateClientRequest request) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String message = dbClient.addClient(
                companyId,
                request.getClientName().trim(),
                request.getClientPhone().trim(),
                request.getBranchId(),
                request.getGender().trim(),
                request.getDesc() == null ? "" : request.getDesc().trim()
        );

        String safeMessage = message == null ? "the user not added -> error in server!" : message;
        String lowerMessage = safeMessage.toLowerCase();
        String found = (lowerMessage.contains("exist") || lowerMessage.contains("taken")) ? "true" : "false";

        if ("true".equals(found)) {
            log.info("Rejected duplicate client create for company {} branch {} phone {}", companyId, request.getBranchId(), request.getClientPhone().trim());
        } else {
            log.info("Created client for company {} branch {} phone {}", companyId, request.getBranchId(), request.getClientPhone().trim());
        }

        Map<String, String> response = new HashMap<>();
        response.put("title", safeMessage);
        response.put("found", found);
        return response;
    }
}
