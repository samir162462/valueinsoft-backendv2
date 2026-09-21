# Runtime endpoint inventory

`EndpointInventoryContractTest` reads Spring MVC's effective runtime mappings,
validates that no method/path pair is duplicated, assigns an initial consumer
and owner candidate, and writes:

`target/production-readiness/endpoint-inventory.json`

The backend CI uploads that file and the generated OpenAPI document as the
`api-contracts` artifact.

The runtime inventory is authoritative for method/path/controller discovery.
Ownership values marked `CONVENTION` and `PENDING_MANUAL_REVIEW` are a baseline,
not final proof that the endpoint has the correct consumer or authorization.
They must be replaced by reviewed endpoint ownership metadata as the production
readiness program moves through each domain.

Reviewed mappings use `@EndpointOwnership` at controller or method level. The
annotation records the consumer, owning product surface, required capability,
data scope, lifecycle, and review status. It is contract metadata, not a
replacement for runtime service-layer authorization and tenant validation.

The current snapshot schema is version 2 and contains 683 runtime operations.
Thirty-three active operations and four deprecated operations have explicit
engineering-reviewed ownership metadata; 646 operations remain
convention-derived and pending manual review. The legacy receipt endpoints and
`POST /appSubscription/AddSubscription` are now explicitly deprecated and are
not counted as active frontend-linkage obligations.

Contract tests explicitly enable the full AI controller surface and notification
stream endpoints while parking notification publishing. This prevents a disabled
feature profile from silently replacing real routes with catch-all mappings or
omitting conditionally registered endpoints from the authoritative contract.

The generated inventory is compared byte-for-byte (apart from platform line
endings) with `src/test/resources/contracts/endpoint-inventory-v1.json`. Any
mapping, classification, or authorization change therefore fails CI until it
is reviewed and the snapshot is intentionally regenerated with:

```powershell
.\mvnw.cmd -Dtest=EndpointInventoryContractTest -Dvls.endpoint-contract.update=true test
```

`OpenApiContractTest` downloads the real `/v3/api-docs` document through Spring
MVC, checks unique non-empty operation IDs, and proves a one-to-one method/path
match with every application mapping.

Every reviewed operation must eventually identify:

- consumer type and owning UI or external/internal service;
- server-side capability and company/branch scope;
- request and response contract;
- idempotency and audit behavior for mutations;
- metric and alert ownership;
- contract, authorization, and end-to-end test coverage.
