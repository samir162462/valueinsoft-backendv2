package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Response.Inventory.InventoryApiConventionsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;

@RestController
@RequestMapping("/api/v2/inventory")
@EndpointOwnership(consumer = EndpointOwnership.Consumer.PUBLIC, owner = "inventory-api-contract", dataScope = EndpointOwnership.DataScope.PUBLIC)
@Tag(name = "Inventory API v2", description = "Versioned inventory contract and compatibility endpoints")
public class InventoryV2ContractController {

    @GetMapping("/conventions")
    @Operation(
            summary = "Get Inventory API v2 conventions",
            description = "Returns the pagination, filtering, sorting, error, concurrency, and idempotency contract."
    )
    public InventoryApiConventionsResponse conventions() {
        LinkedHashMap<Integer, String> errorCodes = new LinkedHashMap<>();
        errorCodes.put(400, "VALIDATION_FAILED");
        errorCodes.put(401, "AUTHENTICATION_FAILED");
        errorCodes.put(403, "ACCESS_DENIED");
        errorCodes.put(404, "RESOURCE_NOT_FOUND");
        errorCodes.put(409, "Domain-specific conflict code");
        errorCodes.put(500, "INTERNAL_SERVER_ERROR");

        return new InventoryApiConventionsResponse(
                "2",
                "/api/v2/inventory",
                new InventoryApiConventionsResponse.PaginationConvention(
                        "page",
                        "pageSize",
                        1,
                        25,
                        200,
                        List.of("page", "pageSize", "totalRows", "totalPages", "hasNextPage")
                ),
                new InventoryApiConventionsResponse.FilteringConvention(
                        "JSON request body",
                        "filters",
                        "AND between fields; OR within multi-value fields",
                        "VALIDATION_FAILED"
                ),
                new InventoryApiConventionsResponse.SortingConvention(
                        "sort: { field, direction }",
                        List.of("asc", "desc"),
                        "VALIDATION_FAILED"
                ),
                new InventoryApiConventionsResponse.ErrorConvention(
                        "ApiErrorResponse",
                        List.of("timestamp", "status", "code", "message", "path", "details"),
                        errorCodes
                ),
                new InventoryApiConventionsResponse.ConcurrencyConvention(
                        "expectedVersion",
                        409,
                        "INVENTORY_BALANCE_VERSION_CONFLICT"
                ),
                new InventoryApiConventionsResponse.IdempotencyConvention(
                        "idempotencyKey",
                        201,
                        200,
                        409,
                        "IDEMPOTENCY_KEY_PAYLOAD_CONFLICT"
                )
        );
    }
}
