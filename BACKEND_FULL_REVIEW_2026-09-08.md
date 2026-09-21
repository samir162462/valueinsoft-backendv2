# ValueINSoft backend review

**Implementation checklist:** [Go to the phased plan and completion tracker](#6-implementation-plan-and-completion-tracker).

**Review date:** 8 September 2026  
**Scope:** Backend only — Java/Spring Boot, PostgreSQL, Flyway, APIs, business services, integrations, tests, and deployment configuration.  
**Repository:** `C:\Web\Backend VLS\valueinsoft-backendv2`  
**Base commit:** `0924792f6938aac8bc2b5a8739ad8ae6c26b5e1a`, including the existing uncommitted and untracked source/test changes.  
**Overall release-readiness rating: 4/10 — do not approve this snapshot for production until the critical issue and release blockers are resolved.**

The backend has substantial functionality and useful controls: centralized tenant/capability checks, BCrypt passwords, payment idempotency, transaction boundaries, inventory ledgers, reporting limits, production configuration validation, and many tests. However, public registration can create an owner identity inside an existing tenant. Several additional security and financial-correctness gaps remain. The normal Maven test command currently fails during test compilation.

**Findings:** 1 Critical, 10 High, 5 Medium. These are findings about this source snapshot, not evidence that an attack or production incident has occurred. The overall score is a release-readiness judgment, deliberately reduced by the critical access-control issue and unavailable passing test evidence; it is not an arithmetic average or a compliance certification.

## 1. Review method and limits

- Inventoried **1,388 production Java files**, **308 Java test files**, **96 files declaring REST controllers**, and **219 Flyway SQL files**. The stored endpoint contract contains **682 endpoints**; this was not regenerated successfully during this review.
- Reviewed the security chain and traced high-risk paths through controllers, services, repositories, configuration, and relevant migrations. Sampled POS/inventory, finance/billing, payroll, reporting/AI, notifications/offline sync, and storage. This is a broad static review with focused deep checks, not a claim that every line or every endpoint received exhaustive verification.
- Ran Maven against the current working tree. Dependency resolution succeeded with the required network/filesystem access, then `testCompile` failed on a duplicate class. **No tests executed in that run.** The main compile phase reported existing classes up to date; that is not a fresh clean-build result.
- Compiled the current `User`, AI SQL validator/catalog, exception, and SQL identifier sources into an isolated directory and ran database-free Java probes using synthetic data. These reproduced password-field serialization and missing SQL row-scope enforcement.
- Checked migration version names for duplicates; none were found. Numbering gaps alone are not treated as defects.
- Did not connect to or modify an application database, execute migrations, call payment providers, send messages, or change application source. Generated verification artifacts are under ignored `target/`; this Markdown file is the deliverable.
- Production infrastructure, actual environment variables, PostgreSQL grants/RLS, external proxy rules, backups, restore capability, provider dashboards, and deployed behavior were not inspected. No penetration test, load test, full dependency/CVE scan, Git-history secret scan, or current coverage measurement was completed.
- Docker inspection was unavailable in the sandbox because Docker configuration access was denied. More fundamentally, the duplicate test class prevents the normal integration test lifecycle from reaching execution. PostgreSQL behavior therefore remains unverified in this review.

Ratings use **0–2: unacceptable**, **3–4: major gaps**, **5–6: useful foundation with material gaps**, **7–8: strong with remaining verification**, **9–10: strong and demonstrated operationally**. Scores reflect evidence available here. Shared access-control defects affect every tenant-facing module, even when its internal business logic is stronger.

## 2. Section ratings and advice

| Section | Rating | What is working | Main advice |
|---|---:|---|---|
| Tenant isolation and authorization | **2/10** | Central `TenantScopeGuard` and capability service validate tenant context. | Fix public role/branch assignment first; derive ownership from authoritative membership, not a role string. F01–F02. |
| Authentication and session lifecycle | **4/10** | Signed JWTs, BCrypt-only matching, login throttling, production JWT-secret validation. | Revoke tokens after password/security changes, enforce forced reset in the backend, remove hash exposure, and harden IP handling. F03–F04, F16. |
| API contracts and input handling | **5/10** | Stored endpoint inventory, OpenAPI tests, validation on many DTOs, common error envelopes. | Separate input/output models; enforce business invariants and sanitize database details. F03, F08, F13. |
| PostgreSQL design and migration discipline | **5/10** | Large Flyway history, production validation, clean disabled, positive tenant identifier helpers. | Finish moving runtime DDL into Flyway-owned provisioning; remove automatic development repair. F12. |
| Billing, payments, and finance | **6/10** | Payment attempts/outbox, webhook verification, invoice locks, duplicate detection, decimal finance arithmetic and balanced-journal checks. | Bound provider calls, prove concurrent callback settlement and partial-failure rollback on real PostgreSQL, and monitor uncertain checkout outcomes. F11. |
| POS sales and refunds | **4/10** | Idempotency keys are propagated, receipt sequences use atomic PostgreSQL updates, expected-shift checks exist. | Calculate totals on the server and bind cashier identity to authentication; prove refunds and retry races. F08. |
| Inventory and serialized stock | **6/10** | Transactional posting services, stock ledgers, serialized-unit handling, reconciliation and migration tests. | Run real concurrent stock/serial tests, reconcile legacy and current writers, and establish restore evidence before destructive branch operations. F07, F12. |
| HR and payroll | **4/10** | Payroll calculation/state/validation services, decimal amounts, audit and finance posting integration. | Serialize payment decisions and reject stale updates; add real PostgreSQL payment concurrency tests. F10. |
| Offline sync and notifications | **7/10** | `FOR UPDATE SKIP LOCKED` worker claims, idempotency services, retry/backoff, ticket-authenticated SSE. | Prove multi-worker recovery, ticket replay rejection and authorization changes; explicitly verify which workers are enabled in production. |
| AI and generated SQL | **3/10** | Table restrictions, SQL parsing, timeout/max-row settings, audit trail, production SQL-agent default off. | Parameter presence is not tenant isolation. Keep generated SQL disabled until row filtering is structurally enforced. F05. |
| Reporting and analytics | **7/10** | Dedicated read-only query transaction, statement timeout, parameterized limits, semantic-layer migrations and report execution tests. | Ensure the `*IT` report-definition suite actually executes and test every definition against fresh and upgraded tenants. F07. |
| Storage, uploads, and integration secrets | **4/10** | Generated tenant-prefixed proof keys, signed URLs, AES-GCM token encryption. | Require a real WhatsApp key; enforce upload limits on actual objects, not client metadata. F09, F14. |
| Performance and resource use | **5/10** | Bounded local caches/TTLs, reporting query limits, small connection pool, memory runbooks. | Bound payment network calls; load-test POS alongside reporting/imports and SSE before sizing the five-connection default pool. F11. |
| Observability and incident detection | **4/10** | Actuator/Prometheus, audit tables, graceful shutdown and probe configuration. | Preserve security/operational warnings and monitor database-dependent availability without defeating quiet hours. F15. |
| Deployment and configuration | **6/10** | Java 21 container, non-root runtime, explicit production profile, configuration validator, API docs off by default in prod. | Require CI before image promotion; prove cold starts, restart recovery and provider timeout behavior. Container build skips test execution. |
| Tests and CI release gates | **2/10** | 308 test source files, unit and PostgreSQL CI jobs, JaCoCo and API contract checks. | Fix duplicate test class, include `*IT`, fail when required database suites skip, and establish current coverage. F06–F07. |
| Dependencies and supply chain | **5/10** | Spring Boot dependency management and explicitly pinned major integrations. | Add automated dependency/container/secret scans and an SBOM; no clean vulnerability bill of health can be given from this review. |
| Maintainability and operational documentation | **5/10** | Domain services and substantial module/operations documentation. | Replace the one-line README with a verified onboarding/runbook entry point; reduce very large classes and document restore/deployment ownership. |

## 3. Prioritized findings

### F01 — Critical / P0: anonymous registration can manufacture tenant owner access

**Evidence:** [public registration](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Controller/UserController.java:194>), [role/branch request fields](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Model/Request/SaveUserRequest.java:21>), [database insert](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbUsers.java:137>), [tenant membership calculation](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/security/AuthenticatedEffectiveConfigurationService.java:165>), [owner capability shortcut](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/security/AuthorizationService.java:74>).

`/users/saveNewUser` is explicitly public. It accepts the caller's `userRole` and `branchId`, passes them to `DbUsers.addUser`, and inserts both into `public.users`. Authentication constructs the role-bearing principal from that row. Tenant membership accepts a user whose stored branch belongs to the requested company. After this check, the literal `Owner` principal role receives broad capability access, even without a corresponding authoritative owner assignment.

**Impact:** An anonymous caller can register a fresh account with an existing branch and owner role, then authenticate into the victim tenant's protected paths. The checks exist, but they rely on membership data the caller can create. This is a source-traced critical chain; no victim account or production endpoint was used to reproduce it.

**Do now:** Temporarily restrict this legacy signup route if it is exposed. Split anonymous signup from authenticated employee invitation. Anonymous requests must never choose an existing tenant/branch or privileged role. Assign onboarding identity server-side; require an authorized, tenant-bound invitation for joining an existing company. Validate owner privilege through company ownership or explicit protected role assignments.

**Acceptance:** Through the real security filter chain, anonymous signup with another tenant's branch/privileged role is rejected or stripped of those fields; the resulting account cannot read or mutate that tenant. Test ordinary and owner roles across two real tenants.

### F02 — High / P1: public company onboarding can modify an existing user without proving identity

**Evidence:** [public company endpoint](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Controller/CompanyController.java:127>), [owner resolution](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/company/CompanyService.java:178>), [role promotion](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/company/CompanyService.java:112>).

When `ownerUser` is absent, the public request resolves an existing user by supplied email/name. The flow checks whether that user already owns a company, but does not authenticate the requester as that user. It then creates the company, promotes the selected user to `Owner`, and changes their branch to the first new branch.

**Impact:** A known existing account that does not already own a company can be involuntarily provisioned, promoted, or moved away from its current branch. This is unauthorized account/tenant mutation; it does not by itself give the caller the victim's password or JWT.

**Fix:** Require authenticated ownership or a single-use verified onboarding token for existing accounts. Keep creation of a genuinely new owner account separate. Never use knowledge of an email address as authorization.

**Acceptance:** Anonymous requests referencing another existing user return an authorization error and leave user role, branch, company and billing records unchanged.

### F03 — High / P1: user API responses expose stored password hashes

**Evidence:** [password getter](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Model/User.java:68>), [repository selection](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbUsers.java:19>), [user list response](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Controller/UserController.java:77>).

`User` exposes `getUserPassword()` without a serialization exclusion. Several APIs return `User` instances populated using `USER_SELECT_COLUMNS`, which includes the stored password. A fresh compilation and synthetic Jackson serialization probe confirmed `userPassword` is included. The separate `getUserDetails` query omits the password, but that does not protect the other response paths.

**Impact:** Authorized profile/user-list readers receive credential hashes unnecessarily. This enables offline password guessing and becomes especially severe when combined with F01.

**Fix:** Return dedicated user response DTOs that contain no password field; exclude the password getter from serialization as immediate defense in depth. Keep credential retrieval confined to authentication.

**Acceptance:** Serialize and exercise every user-returning endpoint; assert that passwords/hashes never appear, including nested results and error responses.

### F04 — High / P1: password reset does not revoke JWTs or enforce the reset requirement

**Evidence:** [JWT validation](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/util/JwtUtil.java:81>), [password changes](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbUsers.java:183>), [login reset flag](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Controller/AuthenticateController.java:64>), [production expiration](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/resources/application-prod.properties:47>).

JWT validation checks the role-bearing username and expiration. Password changes update the hash/reset flag but do not change a token version or invalidate JWT issuance time. A stolen token with the same username/role can remain valid after a password reset, for up to the configured lifetime—three days by default. The forced-reset flag is returned to the client; no matching restriction was found in the bearer authentication path.

**Fix:** Add a credential/session version or valid-after timestamp, increment it on password reset and sensitive account changes, and validate it on every request. Use restricted reset-only authorization until the password changes. Shorter access-token lifetime plus controlled refresh/revocation can further limit exposure. Schema changes must use a new Flyway migration. See [OWASP session management](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html).

**Acceptance:** A pre-reset token fails immediately after reset; reset-required users cannot invoke business APIs; password-change and recovery routes remain usable.

### F05 — High / P1, configuration-dependent: AI SQL validates parameter presence instead of row isolation

**Evidence:** [scope checks](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/ai/sql/AiSqlValidator.java:89>), [execution path](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/ai/sql/AiSqlAgentService.java:66>), [SQL executor](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/ai/sql/AiSqlExecutor.java:32>), [production feature default](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/resources/application-prod.properties:96>).

The validator checks whether the SQL text contains `:companyId` or `:branchId`. It does not require the relevant table rows to be constrained by that parameter. A database-free probe against freshly compiled current sources accepted both:

```sql
SELECT :companyId AS requested_company, account_id
FROM public.finance_account LIMIT 1

SELECT :branchId AS requested_branch, product_id
FROM c_1.inventory_branch_stock_balance LIMIT 1
```

Neither statement has a tenant/branch predicate. If generated by the model, these pass validation and are sent to the executor. Table allowlisting, read-only transactions, and row limits do not establish row ownership. Actual cross-tenant visibility depends on database privileges/RLS, which were not inspected.

**Containment already present:** The SQL agent defaults to disabled in production and enabling it requires an explicit production configuration allowance. It defaults on in the base configuration.

**Fix:** Keep it disabled until fixed. Prefer structured, server-compiled queries with mandatory predicates or tenant-scoped views/RLS using a restricted read-only role. Validate every relation and nested query; a parameter in a projection, a string, or a non-restricting Boolean expression must not qualify as isolation.

**Acceptance:** Reject the two examples and predicate-bypass variants; prove zero foreign tenant/branch rows using a real two-tenant database. Do not rely on prompt instructions as a security boundary.

### F06 — High / P1 release blocker: the test source tree does not compile

**Evidence:** [first test](<C:/Web/Backend VLS/valueinsoft-backendv2/src/test/java/com/example/valueinsoftbackend/reporting/RuleBasedNarrativeWriterTest.java:25>) and [second test](<C:/Web/Backend VLS/valueinsoft-backendv2/src/test/java/com/example/valueinsoftbackend/reporting/narrative/RuleBasedNarrativeWriterTest.java:27>) declare the same fully qualified class.

The actual Maven run failed with:

```text
Compilation failure
duplicate class: com.example.valueinsoftbackend.reporting.narrative.RuleBasedNarrativeWriterTest
```

Both files declare package `com.example.valueinsoftbackend.reporting.narrative`. Their different directories do not make them different Java classes. The newer file is part of the existing untracked work reviewed here.

**Fix:** Consolidate the assertions or give the additional test a distinct class name. Do not simply discard coverage. Then run the suite on JDK 21, matching the container/CI target. This review used installed JDK 25 with the project's Java 21 release target; the duplicate-class defect is independent of that version difference.

**Acceptance:** A fresh `mvn test` reaches execution and passes. Publish the actual test count, failures/skips and coverage report for the final commit.

### F07 — High / P1: CI misses the important tests named `*IT`

**Evidence:** [Surefire configuration](<C:/Web/Backend VLS/valueinsoft-backendv2/pom.xml:249>), [integration CI command](<C:/Web/Backend VLS/valueinsoft-backendv2/.github/workflows/ci.yml:79>), [report definition integration test](<C:/Web/Backend VLS/valueinsoft-backendv2/src/test/java/com/example/valueinsoftbackend/reporting/ReportDefinitionExecutionIT.java:59>).

There are eight `*IT.java` files. CI runs `mvn test -Dsurefire.excludedGroups= -Dgroups=postgres`, but the POM has no active Failsafe execution or Surefire include rule for `*IT`. Tags filter discovered tests; they do not make otherwise excluded filenames discoverable. Surefire's documented default patterns are `Test*`, `*Test`, `*Tests`, and `*TestCase`. See [Maven Surefire test discovery](https://maven.apache.org/surefire/maven-surefire-plugin/test-mojo.html).

Five affected classes are PostgreSQL-tagged: `ReportDefinitionExecutionIT`, `InventoryDocumentPhase5MigrationIT`, `NotificationPhase1MigrationIT`, `OpenItemsMigrationIT`, and `ReportingSemanticLayerMigrationIT`. Three external-service `*IT` classes also need explicit execution and safe test environment setup. In addition, several container suites use `disabledWithoutDocker = true`, which can permit skipped database tests to look successful.

**Fix:** Configure Failsafe and run `verify`, or explicitly include the intended classes in Surefire. In the release job, require Docker and fail if any mandatory suite is absent/skipped. Keep external-database suites separate and point them only at disposable test resources.

**Acceptance:** CI reports show each required class by name, with tests executed. Fresh-schema, upgrade-schema, reporting and two-tenant tests must all pass.

### F08 — High / P1: POS trusts submitted totals and cashier identity

**Evidence:** [POS endpoint](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Controller/posController/OrderController.java:84>), [request-to-order mapping](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/OrderService.java:441>), [order persistence](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbPOS/DbPosOrder.java:150>), [limited order validation](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbPOS/DbPosOrder.java:1005>).

The API checks the authenticated caller's sale capability, then passes the request unchanged. Mapping accepts submitted line price/total, order total, discount, income and `salesUser`. Repository validation checks required fields, tenant/branch identifiers and items, but does not establish the arithmetic relationship between these values. The posted order total is then used by downstream finance logic.

**Impact:** An authorized caller or faulty/offline client can submit inconsistent header/line totals and attribute a sale to another cashier. Inventory/serialized checks do not solve financial-value or actor integrity. This path was statically traced; no sale was posted during the review.

**Fix:** Derive cashier identity from the principal. Compute totals and income from validated lines and authoritative cost/price rules. If price overrides are supported, authorize and audit the override separately. Define whether legacy integer amounts represent major or minor currency units and preserve decimal precision consistently with finance.

**Acceptance:** Mismatched line/header totals, fabricated income and foreign cashier identity cannot be persisted. Verify discounts, returns, credit sales, fractional monetary amounts and offline replays end to end.

### F09 — High / P1, configuration-dependent: WhatsApp encryption silently uses a source-known key

**Evidence:** [fallback selection](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/whatsapp/service/WhatsAppTokenEncryptionService.java:34>), [warning-only configuration check](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/whatsapp/config/WhatsAppProperties.java:23>).

If the key is absent or too short, the encryption service substitutes a constant and constructs a padded 32-byte AES key. There is no production-only prohibition in this class, and the production configuration validator does not require the WhatsApp key. Random GCM IVs do not compensate for a known encryption key.

**Impact:** Stored access tokens encrypted under this fallback are recoverable by anyone with the ciphertext and source knowledge. This review did not inspect configured secrets or stored ciphertext, so it does not establish that production uses the fallback.

**Fix:** Require a properly generated key when token storage is enabled; fail startup or explicitly disable the integration otherwise. Define key identifiers and a rotation procedure. If the fallback was used, rotate affected provider tokens and re-encrypt through a controlled process. Never print keys or token values in the report/logs.

**Acceptance:** Production with an absent/invalid key cannot encrypt/store a token; round-trip, tamper detection and rotation tests pass.

### F10 — High / P1: payroll payment writes can race and ignore optimistic-lock failure

**Evidence:** [employee payment](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/payroll/PayrollPaymentService.java:47>), [bulk payment](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/payroll/PayrollPaymentService.java:113>), [run-line read](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbPayroll.java:748>), [run-line update](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbPayroll.java:794>), [versioned run update](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbPayroll.java:715>).

Payment logic reads the remaining salary without a row lock, validates against that snapshot, creates payment records, then writes absolute paid/remaining values. Two requests can read the same remaining amount. The run has a version condition, but `payEmployee` and `payAll` ignore the affected-row count returned by `updateRun`; a zero-row optimistic-lock failure does not trigger rollback.

**Impact:** Under ordinary PostgreSQL read-committed behavior, concurrent requests can create more than one payment while the salary projection reflects only one update. This is a source-established race; actual production isolation settings and concurrent execution were not tested.

**Fix:** Lock the run and relevant lines in deterministic order, or use conditional atomic amount updates with checked row counts. Reject stale version updates and roll back the entire payment. Add a protected idempotency key for retried payment requests through Flyway-managed schema changes.

**Acceptance:** Concurrent employee payments and `payAll` versus employee payment cannot pay more than the remaining salary. A lost optimistic update must return a conflict and leave no new payment/posting records.

### F11 — High / P1 availability: payment HTTP calls have no explicit timeout budget

**Evidence:** [PayMob client](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/PayMobService.java:40>), [Fawry client](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/FawryPayService.java:56>), [checkout processor](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/billing/BillingProviderCheckoutOutboxProcessor.java:46>), [request-path hydration](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/billing/BillingPaymentInitiationCheckoutHydrator.java:22>).

Payment services instantiate plain `RestTemplate` instances without configuring connect/read timeouts. Checkout hydration processes a batch sequentially on the request path. A provider connection/read that stalls can therefore hold up the request and subsequent items without an application-defined deadline.

**Positive qualification:** The current invoice initiation path first records an outbox item; it does not directly perform the provider HTTP call inside that invoice transaction. Preserve that improvement.

**Fix:** Configure connection/read/overall deadlines and bounded concurrent provider calls. Return pending status when the request budget expires. Retry only where provider idempotency and uncertainty handling make it safe; monitor stuck/uncertain attempts.

**Acceptance:** A deliberately slow local provider stub returns control within the configured budget, without duplicate payment creation, while unrelated requests remain responsive.

### F12 — Medium / P2: Flyway-only schema ownership is incomplete

**Evidence:** [company schema creation](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbCompany.java:181>), [branch table drops](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbBranch.java:219>), [compatibility initializer](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Config/SchemaCompatibilityInitializer.java:77>), [development repair default](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/resources/application-dev.properties:30>).

Company creation still executes substantial Java-built DDL. Branch deletion directly drops branch tables with `CASCADE`. A compatibility initializer can alter schema in non-production/default contexts. Development enables automatic Flyway repair, which can normalize checksums before migration and hide changed migration files. See [Flyway repair behavior](https://documentation.red-gate.com/flyway/reference/commands/repair).

**Qualifications:** Production disables automatic repair and the compatibility initializer and validates those settings. Loyalty repository DDL is explicitly limited to H2 tests; it is **not** a PostgreSQL runtime-DDL finding. Calling provisioning functions whose definitions are maintained by Flyway is distinct from maintaining duplicate DDL in Java.

**Fix:** Move remaining schema definitions into versioned Flyway migrations and a clearly defined Flyway-owned tenant-provisioning mechanism. Keep applied migrations immutable. Disable automatic repair in normal development and perform repair only as an explicit, investigated maintenance action. Review branch deletion retention/restore requirements before destructive drops.

**Acceptance:** Fresh and existing tenants converge to the same schema via Flyway-owned definitions. Normal runtime flows contain no independently maintained schema changes; drift checks and restore tests pass. All future schema changes must follow the project's Flyway-only rule.

### F13 — Medium / P2: constraint errors return raw database messages

**Evidence:** [constraint handler](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/ExceptionPack/GlobalExceptionHandler.java:128>), [raw cause extraction](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/ExceptionPack/GlobalExceptionHandler.java:171>).

The general data-access handler is sanitized, but integrity violations return `getMostSpecificCause().getMessage()` in response details. PostgreSQL errors can contain table/constraint names, conflicting keys, or a failing row containing personal data.

**Fix:** Map known constraints to stable public messages; keep detailed causes in access-controlled server logs, with a correlation ID. Also review parser/validation exception messages before returning them verbatim.

**Acceptance:** Duplicate-key, foreign-key and check-constraint failures produce useful public errors without SQL internals or row contents.

### F14 — Medium / P2: presigned proof uploads trust declared file size

**Evidence:** [metadata-only size validation](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/finance/FinanceReconciliationService.java:536>), [presigned PUT request](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Service/S3StorageService.java:35>).

The API checks the caller's declared `fileSize` against 1 MB. The signed PUT request binds content type but does not bind content length or validate the uploaded object's actual size. The client can declare a small file and upload a larger object, unless external storage policy supplies an additional restriction.

**Fix:** Use storage-enforced upload conditions where supported, or upload to a staging area and verify actual length, type/signature and permitted key ownership before accepting the proof. Enforce per-tenant quotas and clean up rejected/orphaned uploads.

**Acceptance:** An oversized object submitted after declaring a small size is rejected or quarantined and never accepted as a finance proof. Verify object ownership on attachment/download too.

### F15 — Medium / P2: production defaults reduce failure visibility

**Evidence:** [logging defaults](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/resources/application-prod.properties:209>), [readiness settings](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/resources/application-prod.properties:218>), [validator requirements](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Config/ProductionConfigurationValidator.java:126>).

Production defaults application logging to `ERROR`, suppressing the `WARN` events used for login throttling, rejected capabilities, integration retries and missing integration key warnings. Readiness includes application state/ping, with DB health disabled. This is intentional for serverless quiet hours, but means a healthy readiness response alone does not demonstrate usable database-backed APIs.

**Fix:** Define a security/operational logger policy that retains useful warnings without logging tokens, payloads or excessive per-request data. Keep liveness independent of the database. Add separate recent-success/error metrics or bounded authenticated synthetic checks for DB-dependent availability, respecting quiet hours.

**Acceptance:** Operators can detect database failures, provider stalls, authorization anomalies and backlog growth while `/livez` remains meaningful and expected database sleep does not cause restart loops.

### F16 — Medium / P2, deployment-dependent: login IP throttling trusts forwarded input and is instance-local

**Evidence:** [client-IP extraction](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/Controller/AuthenticateController.java:68>), [local rate-limit state](<C:/Web/Backend VLS/valueinsoft-backendv2/src/main/java/com/example/valueinsoftbackend/SecurityPack/LoginAttemptService.java:42>).

The controller takes the first `X-Forwarded-For` value without validating the sending proxy. If the edge does not strip/rewrite that header or direct application access is possible, callers can choose their IP rate-limit key. Caffeine counters also reset on restart and are independent per application instance. Username throttling remains in place, so this is not a complete bypass of every login defense.

**Fix:** Accept forwarded identity only through a verified proxy boundary, and ensure direct origin access cannot supply trusted headers. For multiple instances, use shared atomic counters or an edge limiter. Avoid resetting broad attack counters merely because one account logs in successfully.

**Acceptance:** Forged forwarded headers do not change the effective attacker bucket, and repeated attempts are limited consistently across instances and restarts according to the chosen policy.

## 4. Evidence worth preserving

- **Production safeguards:** the production validator requires PostgreSQL credentials, a nonempty sufficiently long JWT secret, explicit HTTPS CORS origins, Flyway validation, disabled clean/repair and guarded risky features. Missing JWT configuration in production should not be described as an unconditionally accepted ephemeral secret; the production validator rejects it.
- **Passwords:** `LegacyAwareBcryptPasswordEncoder` rejects plaintext authentication; do not reintroduce the legacy plaintext fallback. The problems are hash exposure and session lifecycle, not absence of hashing.
- **Payments:** inspected webhook paths verify provider callbacks before settlement, compare attempts/amounts, lock invoice/payment context and track processed events. Finance journal services validate balanced debit/credit entries. These controls deserve real database concurrency tests, not removal.
- **Reporting:** the normal report engine uses compiled parameterized SQL, bounded result limits, a separate read-only transaction and a local statement timeout. F05 concerns the generated AI SQL path, not proof that every reporting query lacks isolation.
- **Notifications/offline:** the SSE endpoint has ticket redemption in its controller despite its `permitAll` security-chain entry; it is not simply anonymous data streaming. Offline repositories use worker claims with `SKIP LOCKED`; test recovery/replay around these controls.
- **Memory:** local caches have bounded entries and TTLs. The default small pool and quiet-hour configuration are deliberate resource decisions; validate them against measured concurrency instead of increasing limits blindly.

## 5. Verification results

| Check | Result | Meaning |
|---|---|---|
| Production/test/migration inventory | Completed | 1,388 Java production files; 308 test Java files; 219 migration SQL files; 682 stored contract endpoints. |
| Duplicate Flyway version-name scan | Passed | No duplicate version prefixes found. Does not establish SQL validity or migration success. |
| Offline Maven test attempt | Environment-blocked | Parent dependency was not available through the restricted offline cache view. |
| Network-enabled Maven `test` | **Failed at test compilation** | Duplicate `RuleBasedNarrativeWriterTest`; no tests ran. |
| Fresh compile of isolated probe sources | Passed | Current selected model/AI sources compiled using Java 21 target. |
| Synthetic user serialization | **Defect reproduced** | `USER_SERIALIZATION_INCLUDES_PASSWORD_FIELD=true`. |
| Company-scoped AI SQL probe | **Defect reproduced** | A company parameter only in the projection was accepted. |
| Branch-scoped AI SQL probe | **Defect reproduced** | A branch parameter only in the projection was accepted. |
| CI test-discovery inspection | **Gap confirmed** | No configured discovery/execution for the eight `*IT` classes. |
| Real PostgreSQL migration/concurrency tests | Not executed | Cannot certify fresh install, upgrade correctness, payroll races or provider replay safety. |
| Full current coverage | Unavailable | JaCoCo is configured, but this run never executed tests; old artifacts are not current evidence. |
| Vulnerability/secret-history scan | Not completed | No claim that dependencies, Git history or deployed secrets are clean. |
| Live deployment/load/backup restore | Not tested | Requires a controlled environment and operational evidence. |

Reproduction command for the normal test lifecycle, after repairing F06:

```text
mvn -B --no-transfer-progress test
```

Current PostgreSQL-tagged `*Test` command, which still does not solve F07 by itself:

```text
mvn -B --no-transfer-progress test -Dsurefire.excludedGroups= -Dgroups=postgres
```

After configuring Failsafe or explicit includes, use the resulting `verify`/test command and inspect executed class names. Run migrations only against disposable PostgreSQL containers for testing. Never aim these suites at production or a shared development database.

## 6. Implementation plan and completion tracker

**Plan added:** 8 September 2026. **Scope:** backend only. This plan translates the review into future work; it does not claim that fixes have been implemented or that findings have been revalidated since the review.

**Execution update — 8 September 2026:** Phase 0 preparation is complete as recorded below. The original plan began at Phase 1; Phase 0 was added for the requested preparation/baseline step. F01–F16 remain open, and the original review ratings remain the baseline assessment.

### How to use this tracker

- Change `- [ ]` to `- [x]` only after that specific step is finished. Leave blocked or unverified steps unchecked and record the reason in the completion record.
- If a conditional step is verified as not applicable, record `N/A` and the reason beside it before checking it. Missing access, missing evidence or an unfinished dependency is not `N/A`.
- Use **P00** for preparation, the finding IDs **F01–F16** for remediation, **I01–I08** for improvements, and **G01** for preserving existing strengths. Use the step IDs in commits, PRs and progress updates.
- Check a package's **COMPLETE** item only after its implementation and acceptance steps pass and its evidence record is filled. A disabled feature or temporary restriction is containment, not a completed permanent fix.
- Record deployment separately. A fix verified locally is not automatically deployed; note `not deployed` until deployment is actually verified. Section 7 remains the final release gate.
- Before implementing each package, recheck the current source and its linked finding. If another change already fixed it, verify the behavior and record evidence rather than applying a duplicate fix. Do not mark an item complete from the original review alone.
- Use **new Flyway migrations for every required database change**, including constraints, backfills and provisioning-function changes. Choose the next available version at implementation time; do not edit applied migrations or change the database manually. Each schema-changing package must prove fresh-install and upgrade behavior on disposable PostgreSQL.
- Keep work in small, reviewable changes. Record API compatibility impacts, configuration changes and rollback/forward-recovery steps for affected packages. Preserve existing working-tree changes. No frontend implementation is included; document any client contract impact before changing an endpoint.

### Phase order and dependencies

| Order | Priority | Packages | Exit condition |
|---|---|---|---|
| 0 | Preparation and verification baseline | P00 | Existing work is preserved, the current build/toolchain is assessed, and unresolved prerequisites are recorded. This does not require or imply a passing test suite. |
| 1 | Critical containment and fix | F01 | The anonymous tenant-owner access path is closed; permanent-fix verification waits for the test foundation if needed. |
| 2 | High: verification foundation | F06, F07 | Unit tests compile and required PostgreSQL suites are discovered and executed. |
| 3 | High: accounts, secrets and data isolation | F02, F03, F04, F05, F09 | Identity/credential boundaries pass negative tests; unsafe integration configuration fails safely. |
| 4 | High: financial correctness and availability | F08, F10, F11 | Monetary invariants, concurrency and provider deadlines pass verification. |
| 5 | Medium: database, API and operational hardening | F12, F13, F14, F15, F16 | Migration ownership, safe errors/uploads and operational controls are verified. |
| 6 | Improvements toward a stronger backend | I01–I08 | Domain recovery, supply chain, performance, coverage and operations have recorded evidence. |
| 7 | Preserve good controls and reassess | G01 and section 7 | Existing strengths remain intact; final release evidence and updated ratings are recorded. |

Contain F01 first. If exposed, restrict the unsafe existing-user onboarding path, keep generated SQL disabled and verify WhatsApp key configuration immediately as well; these short containment steps do not need to wait for their phase. F06/F07 are pulled forward because they enable reliable verification of all later work. Independent fixes may be prepared alongside this foundation, but no package is complete without its acceptance evidence.

### Phase 0 — Preparation and baseline · completed

#### P00 — Preserve the starting point and establish verification readiness

**Scope decision:** The saved plan had no Phase 0. For this execution, Phase 0 means preparation for the numbered remediation phases; it does not renumber Phase 1 or close the critical F01 finding. **Depends on:** none.

- [x] **P00.1** Read the workspace instructions and confirm backend-only scope, existing phase numbering, and Flyway-only database changes.
- [x] **P00.2** Capture the base commit and full tracked/untracked status; preserve a separate snapshot of current source, build and CI inputs, including existing uncommitted changes. Verify all **1,945 copied files** against SHA-256 hashes.
- [x] **P00.3** Locate and verify **Zulu JDK 21.0.10** and Maven **3.9.12**, without changing the machine's default Java or project settings.
- [x] **P00.4** Compile the isolated snapshot with JDK 21 using `mvn -B --no-transfer-progress test-compile`; record successful compilation of **1,388 production Java files** and failed compilation of the **308 test source files** because of duplicate `RuleBasedNarrativeWriterTest`. This checked item means the baseline run was completed and recorded, not that the build passed.
- [x] **P00.5** Check Docker availability and record the result: the `docker_engine` named pipe is absent, so the engine is unavailable. No container or application database was started or contacted.
- [x] **P00.6** Recheck the public signup role/branch assignment path, duplicate test declaration and CI test-discovery configuration. F01, F06 and F07 still require implementation; no remediation checkbox was marked complete.
- [x] **P00.7** Confirm that the existing `testpg` integration base supplies a disposable PostgreSQL/pgvector container and Flyway migrations. Record the remaining prerequisite of an available Docker engine and prevent any fallback to a shared/application database.
- [x] **P00.8** Compare live source/build/CI inputs to the saved manifest after verification: **zero changed files**. Preserve the existing source changes and record evidence in this same report.
- [x] **P00.COMPLETE** Preparation and baseline assessment finished; build/test/runtime limitations are explicitly recorded below. Production readiness and permanent fixes remain unverified/open.

**Record:** Owner: Codex | Base revision: `0924792f6938aac8bc2b5a8739ad8ae6c26b5e1a` plus preserved working-tree changes | Commit/PR: none created | Completed: 8 September 2026 | Deployment: none | Source/database fixes: none.

**Evidence:** [source manifest](<C:/Web/Backend VLS/valueinsoft-backendv2/target/phase0-20260908-0204/source-manifest.json>), [starting Git status](<C:/Web/Backend VLS/valueinsoft-backendv2/target/phase0-20260908-0204/git-status-before.txt>), [JDK version](<C:/Web/Backend VLS/valueinsoft-backendv2/target/phase0-20260908-0204/java-version.txt>), [fresh compilation log](<C:/Web/Backend VLS/valueinsoft-backendv2/target/phase0-20260908-0204/compile.log>), [readiness results](<C:/Web/Backend VLS/valueinsoft-backendv2/target/phase0-20260908-0204/readiness.json>).

The snapshot and logs are local verification artifacts under ignored `target/phase0-20260908-0204`; a future root `mvn clean` removes them. They preserve selected source/build inputs, not a Git repository backup, database backup or deployable recovery image. The durable outcome and limitations are summarized in this report; retain required evidence outside `target/` before cleanup.

| Baseline item | Actual result | Next action |
|---|---|---|
| Source/build/CI snapshot | 1,945 files copied and hash-verified; no original input changes | Preserve the existing work while implementing small fixes. |
| JDK 21 production compilation | Passed from a fresh isolated copy | Use the verified JDK explicitly for subsequent checks. |
| Test compilation | Failed; duplicate fully qualified test class, exit code 1 | Implement F06; do not disable or discard useful assertions. |
| Unit/integration test execution | Zero tests executed; `test-compile` does not execute tests | Run unit tests after F06 and required PostgreSQL suites after F07/runtime readiness. |
| Docker engine | Unavailable: named pipe not found | Start/provide the engine before Testcontainers verification; do not claim skipped suites pass. |
| Critical signup path | Still present in current source | Phase 1/F01 remains the first security implementation priority. |
| Integration discovery | Eight `*IT` classes; intended discovery still not configured | Implement F07 after restoring compilation. |
| Database and deployment | Untouched | Any later DB changes must use new Flyway migrations; deployment is separately tracked. |

**Next implementation:** Phase 1/F01, with F06/F07 as the already documented verification dependencies. Phase 0 completion does not imply F01 containment, a passing backend test suite, available PostgreSQL integration tests or production approval.

### Phase 1 — Critical

#### F01 — Close anonymous tenant-owner access · P0

**Main code:** `UserController`, `PublicRegistrationRequest`, `SaveUserRequest`, `DbUsers`, `AuthorizationService`, `AuthenticatedEffectiveConfigurationService`. **Depends on:** no containment prerequisite; F06/F07 for final test evidence.

- [x] **F01.1** Reproduce the unsafe signup-to-authorization chain in an isolated fixture and identify every public account-creation entry point.
- [ ] **F01.2** If deployed and exposed, restrict the unsafe legacy route while preserving an explicitly safe onboarding path; record the actual environment and containment evidence.
- [x] **F01.3** Separate anonymous signup from tenant employee invitation; assign initial role and tenant/branch state server-side and reject unauthorized membership/privilege fields.
- [x] **F01.4** Require a valid tenant-bound invitation or authorized administrator for existing-tenant membership, and resolve owner authority from protected ownership/role assignments.
- [ ] **F01.5** Where needed, introduce invitation/assignment constraints and a reviewed backfill through new Flyway migrations; investigate suspicious historical assignments without automatically deleting legitimate users.
- [ ] **F01.6** Verify through the real filter chain: owner-role injection, foreign branch/company access, invalid/replayed invitation, ordinary signup and legitimate tenant-owner actions across two PostgreSQL tenants.
- [ ] **F01.COMPLETE** Permanent fix implemented and acceptance evidence recorded; containment alone does not close this finding.

**Record:** Owner: ___ | Commit/PR: ___ | Test evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

### Phase 1 execution — 12 September 2026

**Status: local security implementation complete; F01 remains open for PostgreSQL acceptance, deployment review and historical-assignment investigation.** No production deployment or application database was changed. Original ratings remain the review baseline, not a post-deployment reassessment.

**Implemented and verified locally**

- [x] Public `/users/saveNewUser` now uses a dedicated `PublicRegistrationRequest`. The backend always writes role `Client` and branch `0`. Optional role/branch/gender fields can be omitted; the existing frontend payload (`Client`, string `"0"` for branch/gender) remains supported. Owner/Admin role values, the legacy `role` alias carrying Owner, and nonzero/negative branches return 400 before persistence.
- [x] `/users/saveUser` remains the authenticated administrator flow. Existing `users.account.create` checks validate target branch scope before writing membership; local filter-chain tests cover anonymous denial, foreign-branch denial, authorized creation and forced password reset.
- [x] Broad owner access now requires the persisted `Company.ownerId` to equal the authenticated user's database ID, after tenant/branch validation. A branch member carrying an `Owner` label no longer receives the owner shortcut. Recorded owners retain access even when their legacy role label differs; explicit capability grants remain supported.
- [x] Reproduced the original exploit using the saved Phase 0 source in `target/phase1-before`: anonymous Owner signup into fixture branch 11, actual `/authenticate`, JWT filter and tenant user-list request returned **200**, where the new regression requires rejection. The corrected implementation rejects the signup. A separately seeded forged Owner also received 200 before the fix and now receives 403.
- [x] Inventoried the public account-creation paths: `/users/saveNewUser` and `/Company/saveCompany` (`CompanyService.resolveOrCreateOwner`). The latter's existing-user identity-proof issue remains **F02**, unchanged by this work. This phase does not claim that every anonymous onboarding issue is resolved.
- [x] Added `PublicRegistrationSecurityTest`: 12 passing cases through the actual MVC/security/authentication/JWT components and tenant resolver, with isolated repository fixtures for two companies. Updated three existing owner-authorization test fixtures to explicitly model recorded ownership.
- [x] Added `PublicRegistrationPostgresTest`: full application, real repositories, three acceptance tests for two PostgreSQL tenants. Its test-only data fixture is `src/test/resources/db/phase1-fixture/V999900__phase1_signup_test_tenants.sql`, loaded through Flyway only for that test. It is outside production migration locations. No production migration is necessary for the local fix because ownership is already recorded.
- [x] Resolved the F06 compilation prerequisite by renaming the additional narrative test to `RuleBasedNarrativeWriterEdgeCasesTest`, retaining both suites and all 18 passing cases. This does not close F06: the full default suite still has the failures below.

**Verification evidence**

All runs used JDK 21. Fresh output was built under `target/phase1-validation`; this avoids stale IDE-generated classes without deleting the saved Phase 0 evidence. Base commit is `0924792f6938aac8bc2b5a8739ad8ae6c26b5e1a` plus the pre-existing uncommitted work and this phase's changes. No commit was created.

| Check | Result | Evidence |
|---|---|---|
| Fresh compile | 1,389 main and 310 test source files compiled | `target/phase1-final-targeted.log` / `target/phase1-postgres.log` |
| Targeted security, owner, narrative and memory-contract suites | 50 tests passed, zero failures/errors/skips; subsequently added end-to-end exploit case also passed in final suite | `target/phase1-final-targeted.log` |
| Final default suite | 1,425 reported; **1,419 passed, 4 failures, 1 error, 1 skipped** | `target/phase1-final-suite.log` and `target/phase1-validation/target/surefire-reports` |
| New full-chain security suite | **12 passed**, including signup → authenticate → tenant authorization regression | `PublicRegistrationSecurityTest` report in the final suite |
| Before-fix comparison | 97 tests; 11 failures and 1 error, including seven security assertions exposing old behavior and all five unrelated failing cases | `target/phase1-before-regression.log` |
| Explicit PostgreSQL acceptance run | **3 skipped, 0 executed**: Testcontainers could not find a Docker engine. Maven's success status is not acceptance evidence | `target/phase1-postgres.log` |
| Input provenance | SHA-256 source manifest and changes versus the frozen Phase 0 manifest | `target/phase1-source-manifest.json`, `target/phase1-changes-from-baseline.json` |

The five remaining default-suite failures reproduce against the saved Phase 0 source:

1. `PosSalePostingServiceTest.doesNotConsultCreditControlForASupplierBuyer` — mock interaction mismatch.
2. `PosSalePostingServiceTest.opensAnItemForTheFullTotalAndRecordsTheDepositSeparately` — mock interaction mismatch.
3. `PosSalePostingServiceTest.recordsNoReceiptWhenNothingWasPaidUpFront` — mock interaction mismatch.
4. `FinanceJournalServiceTest.aLineCarryingBothADebitAndACreditIsRejected` — expected `FINANCE_JOURNAL_LINE_AMOUNT_INVALID`, received `FINANCE_JOURNAL_UNBALANCED`.
5. `PosReceiptNumberingIntegrationTest.testFirstReceiptGeneration` — PostgreSQL advisory-lock SQL executed on H2.

These remain Phase 2 verification work; no assertions or suites were disabled to obtain a passing result. The default PostgreSQL tag exclusion and existing `*IT` discovery gap remain F07. One additional owner-fixture failure was corrected as part of this phase. A missing Dockerfile in the first validation copy was corrected in the copy; its contract now passes.

**Remaining acceptance and operational checkboxes**

- [ ] **F01.2:** Establish whether the affected build is deployed/exposed and record actual containment/deployment evidence. No deployment environment was accessed in this run.
- [ ] **F01.5:** Review historical users carrying privileged labels or suspicious branch/role assignments, including protected role-assignment tables. Investigate before modifying legitimate accounts; any required database correction must use a reviewed Flyway migration. The code fix does not undo historical assignments.
- [ ] **F01.6:** Start a working Docker engine and execute the PostgreSQL acceptance test. The Java acceptance test compiles, but the full migration chain and new SQL fixture have **not run on PostgreSQL** in this phase.
- [ ] Run administrator membership creation against real PostgreSQL as well as the passing local fixture. Invitation validation/replay is **not applicable to this implementation**: it retains the existing authorized-administrator route and introduces no invitation API.
- [ ] Complete F06/F07 verification dependencies and deployment acceptance before checking **F01.COMPLETE**.

Re-run from the repository root using JDK 21 and a fresh source copy (refresh `target/phase1-validation` after any edits):

```powershell
$env:JAVA_HOME = 'C:\Users\SAM\.jdks\azul-21.0.10'
.\mvnw.cmd -f target/phase1-validation/pom.xml test
.\mvnw.cmd -f target/phase1-validation/pom.xml '-Dtest=PublicRegistrationPostgresTest' '-Dsurefire.excludedGroups=' '-Dgroups=postgres' test
```

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace changes | Local evidence: above | Completed: F01.1/F01.3/F01.4 and F06.1/F06.2/F06.4 | Deployment: not performed | Next: Phase 2 verification repairs, then PostgreSQL/deployment acceptance. F01.COMPLETE stays unchecked.

### Phase 2 — High: restore trustworthy verification

#### F06 — Repair duplicate test compilation · P1

**Main code:** the two `RuleBasedNarrativeWriterTest` files. **Depends on:** none.

- [x] **F06.1** Compare both test classes and identify unique assertions and fixtures that must be retained.
- [x] **F06.2** Consolidate them or rename the additional class so fully qualified names are unique, preserving useful coverage.
- [x] **F06.3** Run a fresh test lifecycle in an isolated JDK 21 build workspace; resolve remaining actual compilation/test failures without disabling tests or assertions.
- [x] **F06.4** Record executed tests, failures and skips against the exact source revision; retain the build log.
- [x] **F06.COMPLETE** The normal unit-test lifecycle compiles and passes on JDK 21.

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace | Test evidence: `target/phase2-full-suite.log` | Completed: 12 September 2026, F06 | Deployment: not applicable | Blocker/notes: 1,423 default tests passed; resource tests remain F07.

#### F07 — Execute required integration suites in CI · P1

**Main code:** `pom.xml`, `.github/workflows/ci.yml`, PostgreSQL test configuration. **Depends on:** F06.

- [x] **F07.1** Inventory current `*Test`/`*IT` classes, tags and external-resource requirements; identify the mandatory release suites by name.
- [x] **F07.2** Configure Failsafe with `verify` or explicit Surefire includes; ensure discovery and tag filters agree and suites do not execute twice unintentionally.
- [x] **F07.3** Require Docker for mandatory container suites and fail CI when required suites are missing, skipped or execute zero tests.
- [x] **F07.4** Separate externally configured database/Redis tests from container tests; use disposable resources and never fall back to an application database.
- [ ] **F07.5** Run fresh-install, upgrade, report-definition and two-tenant suites; publish class-level results and logs even when a job fails.
- [ ] **F07.COMPLETE** CI demonstrates execution and success of every mandatory suite, including the previously missed `*IT` classes.

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace | CI evidence: local gate/discovery evidence below; no remote CI run | Completed: F07.1–F07.4 implementation | Deployment: not applicable | Blocker/notes: Docker unavailable locally; F07.5/F07.COMPLETE remain open.

### Phase 2 execution — 12 September 2026

**Status: F06 complete; F07 discovery and CI enforcement implemented, resource execution still pending.** The backend default lifecycle now passes from a fresh JDK 21 build copy. Production application logic and production database schemas were not changed in this phase. No commit, push, deployment or remote CI run was performed.

**Completed work**

- [x] Corrected POS order-ID mock matchers from `int` to `long`, including exact `501L` assertions where the fixture defines that order. The receivable amount, deposit, supplier and no-payment assertions remain enforced. All 18 POS posting tests pass.
- [x] Made the invalid debit-and-credit line fixture balance overall. It now isolates the line-validity rule rather than failing the earlier journal-total rule. The expected `FINANCE_JOURNAL_LINE_AMOUNT_INVALID` assertion is unchanged; all 66 finance journal tests pass. No finance validation behavior was changed.
- [x] Moved `PosReceiptNumberingIntegrationTest` from the H2 application context to a real PostgreSQL repository/transaction fixture. Its original first-receipt assertions remain, with added idempotent-replay and next-sequence assertions. Setup SQL was moved into test-only Flyway migration `src/test/resources/db/receipt-fixture/V1__receipt_numbering_fixture.sql`. This is a focused receipt-repository test; it does not claim whole-order-service acceptance. Its PostgreSQL execution remains pending and CI now requires it.
- [x] Added explicit Surefire discovery for both existing `*Test` conventions and `*IT`, using one runner so the same suites are not scheduled twice. Empty test selections fail. The default build excludes the `postgres` and `external-services` groups; dedicated CI jobs explicitly select them.
- [x] Classified all five opt-in external-service suites separately. Customer behavior and local Flyway tests now refuse database names without the disposable `notif_` prefix. Customer behavior initializes its disposable database through the production Flyway migrations instead of relying on a preconfigured application schema.
- [x] Added a required-class manifest and report verifier in `scripts/required-test-suites.json` and `scripts/verify_test_reports.py`. The verifier checks source inventory, external CI matrix coverage, missing/empty suites, malformed reports, failures/errors and skipped test cases. Its five unit tests pass.
- [x] Updated `.github/workflows/ci.yml`: Docker preflight for container suites; five separate external-service matrix jobs with fresh PostgreSQL/Redis service containers and explicit test-only configuration; report verification even after failures; report uploads on failure as well as success. No application database/Redis endpoint is used as a fallback.

**Required suite inventory**

| Group | Mandatory classes | Resource/coverage |
|---|---|---|
| `postgres` | `FlywayMigrationSmokeTest` | Fresh-install production migration chain and compatibility fixtures |
| `postgres` | `InventoryDocumentPhase5MigrationIT`, `NotificationPhase1MigrationIT`, `OpenItemsMigrationIT`, `ReportingSemanticLayerMigrationIT` | Migration constraints, tenant provisioning and upgrade/semantic behavior |
| `postgres` | `ReportDefinitionExecutionIT` | Production report definitions against PostgreSQL |
| `postgres` | `PublicRegistrationPostgresTest` | Two-tenant signup/ownership acceptance from Phase 1 |
| `postgres` | `PosReceiptNumberingIntegrationTest` | PostgreSQL advisory locks, receipt sequence and replay |
| `external-services` | `NotificationPhase2ExternalPostgresIT`, `NotificationPhase3ExternalPostgresIT` | Individually isolated `notif_ci` PostgreSQL service databases |
| `external-services` | `NotificationPhase2ExternalRedisIT` | Dedicated disposable Redis service; never shared application Redis |
| `external-services` | `CustomerBehaviorRepositoryPostgresEquivalenceTest`, `FlywayLocalPostgresSmokeTest` | Individually isolated PostgreSQL service databases initialized through Flyway |

All eight previously undiscovered `*IT` classes are assigned to the required inventory: five in `postgres`, three in `external-services`. The manifest contains eight container-managed classes and five external-service classes in total.

**Verification evidence**

| Check | Result | Evidence |
|---|---|---|
| Targeted POS and finance suite | **84 passed**, zero failures/errors/skips | `target/phase2-targeted.log` |
| Fresh default lifecycle, JDK 21 | **1,423 passed**, zero failures/errors/skips; build success | `target/phase2-full-suite.log` |
| Test-count reconciliation | Phase 1 reported 1,425 including the failing H2 receipt test and skipped local Flyway test. Both now belong to mandatory resource suites; neither assertion set was disabled | Suite inventory above |
| Container suite discovery | Eight classes, **56 tests discovered, all 56 skipped** because Docker has no working engine | `target/phase2-postgres.log` |
| External-service discovery | Five classes, **19 tests discovered, all 19 skipped** because explicit test service settings are absent locally | `target/phase2-external.log` |
| Skip enforcement | Both report gates exit **1**, correctly rejecting Maven's success-with-skips results | `target/phase2-postgres-gate.log`, `target/phase2-external-gate.log` |
| Report-verifier unit tests | **5 passed**; missing/empty, failed, errored, skipped, malformed and unlisted-suite cases covered | `target/phase2-report-gate-tests.log` |
| Inventory + workflow | Inventory matches manifest and external CI matrix. YAML parsed successfully: three jobs, five matrix entries, two disposable services | `target/phase2-suite-inventory.log`, `target/phase2-workflow-validation.log` |
| Source provenance | Fresh source/build copy in `target/phase2-validation`; SHA-256 input manifest and comparison with Phase 1 source | `target/phase2-source-manifest.json`, `target/phase2-changes-from-phase1.json` |

Validation used base commit `0924792f6938aac8bc2b5a8739ad8ae6c26b5e1a` plus the existing working changes, Phase 1 and this phase. Existing work was preserved. Class reports are retained under `target/phase2-validation/target/surefire-reports`. The initial sandboxed Maven attempt could not access dependencies; the approved run with the existing Maven cache completed successfully.

**Remaining checkboxes**

- [ ] **F07.5:** Execute all eight container-managed suites on a working Docker engine; require successful fresh-install, upgrade, report and two-tenant results, including the new receipt fixture.
- [ ] Execute each of the five external-service matrix entries against its own fresh CI services. Migration/SQL failures discovered there must be repaired without bypassing assertions or skip checks.
- [ ] **F07.COMPLETE:** Retain an actual passing remote CI run with class reports. Workflow YAML validation and local skip-gate failures are not proof of a successful CI run.
- [ ] Revisit **F01.6/F01.COMPLETE** after PostgreSQL and deployment/historical-assignment acceptance. Phase 2 does not close these Phase 1 obligations.

Reproduce the default run with JDK 21 and a refreshed isolated source copy:

```powershell
$env:JAVA_HOME = 'C:\Users\SAM\.jdks\azul-21.0.10'
.\mvnw.cmd -f target/phase2-validation/pom.xml test
# Requires a working Docker engine; the report gate must also succeed.
.\mvnw.cmd -f target/phase2-validation/pom.xml '-Dsurefire.excludedGroups=' '-Dgroups=postgres' test
python -B scripts/verify_test_reports.py --group postgres --reports target/phase2-validation/target/surefire-reports
```

For external-service execution, use the explicit disposable-service configuration in the CI matrix. Do not substitute an application database or shared Redis server. Next independently implementable work is Phase 3 identity/secrets/isolation; F07 remains an outstanding release gate.

### Phase 3 — High: identity, secrets and isolation

#### F02 — Protect existing-user company onboarding · P1

**Main code:** `CompanyController`, `CompanyService`, `CreateCompanyRequest`. **Depends on:** F01 identity decisions; F06/F07 verification.

- [x] **F02.1** Separate new-owner creation from existing-account onboarding and document the compatible request contract.
- [x] **F02.2** Require authenticated ownership or a verified single-use onboarding token before selecting an existing account; remove email/name-only authorization.
- [x] **F02.3** Keep user role/branch changes, company creation and billing setup atomic; define safe repeated-request behavior and add Flyway-managed token/idempotency storage if required.
- [ ] **F02.4** Verify unauthorized, expired/replayed-token and duplicate requests leave all account/company/billing state unchanged; verify legitimate new and existing-owner onboarding.
- [ ] **F02.COMPLETE** Another user's identity cannot be promoted or reassigned through public onboarding.

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace | Test evidence: Phase 3 batch below | Completed: F02.1–F02.3 implementation | Deployment: not performed | Blocker/notes: V221, PostgreSQL concurrency/rollback acceptance and rollout review remain open.

#### F03 — Remove passwords and hashes from responses · P1

**Main code:** `User`, user-returning controllers, `DbUsers`, response DTOs. **Depends on:** F06; use F07 for endpoint/database coverage where needed.

- [x] **F03.1** Inventory every direct/nested `User` response, exported user object and response mapper that can contain credential fields.
- [x] **F03.2** Introduce credential-free response DTOs and a serialization exclusion as defense in depth; keep password selection limited to authentication and password operations.
- [x] **F03.3** Update OpenAPI/endpoint contracts and callers within the backend without changing authorized profile fields unnecessarily.
- [x] **F03.4** Verify actual configured JSON serialization and HTTP responses contain no password/hash in profile, user list, search, nested results or errors; confirm login/password updates still work.
- [x] **F03.COMPLETE** All identified response paths are credential-free and regression checks pass.

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace | Test evidence: `target/phase3-final-suite.log` and credential repository/HTTP tests | Completed: 12 September 2026, F03 locally | Deployment: not performed | Blocker/notes: release remains subject to F01/F02/F07 acceptance.

### Phase 3 execution — first batch, 12 September 2026

**Status: F03 locally complete; F02 implementation complete with database acceptance open. F04, F05 and F09 remain unimplemented in this batch.** No deployment or application-database migration was performed. The original section ratings remain the audit baseline.

**F02 — identity-bound company onboarding**

- [x] Kept `/Company/saveCompany` compatible with public **new-owner** registration through nested `ownerUser`. Existing-account onboarding now requires an authenticated principal; anonymous requests return 401 before account lookup or writes.
- [x] The existing owner is loaded from the authenticated username, using `SELECT ... FOR UPDATE` inside the existing company-creation transaction. Body email/name fields no longer select the account. The exact authenticated username is preserved, so whitespace cannot redirect ownership to another account.
- [x] Preserved the legacy payload contract: with `ownerEmail`, it must match the authenticated account's email and `ownerName` remains a display label; without `ownerEmail`, `ownerName` must identify the authenticated username. Mismatches return 403 before company, branch, role or billing changes.
- [x] Prevented self-onboarding from silently reassigning an existing branch member or an account with an active protected tenant-role assignment. Those accounts require a separate authorized transfer workflow. Existing-owner duplicates remain conflicts.
- [x] Kept company creation, role/branch changes and billing/bootstrap steps in the service transaction. The account-row lock serializes existing-account onboarding attempts. Added **V221__user_identity_uniqueness.sql** to enforce exact username/email uniqueness across signup and new-owner onboarding, closing the check-then-insert race. Existing null emails remain permitted.
- [x] V221 explicitly refuses pre-existing duplicate usernames/emails with a generic review-required error. It does not delete, merge or change users, and contains no credential values. The existing V220 migration was preserved.
- [x] Local regression tests cover anonymous denial, cross-account email/name denial, real JWT-filter authentication, exact-username handling, existing branch/role membership denial, new-owner success, authenticated legacy onboarding, duplicate ownership and provisioning failure handling.
- [ ] Execute V221 on a disposable PostgreSQL copy with representative existing data, verify duplicates block rollout without data changes, and resolve any historical conflicts through reviewed Flyway work.
- [ ] Execute the new concurrent signup test plus real PostgreSQL onboarding concurrency and rollback acceptance. Mock-based provisioning failure assertions do not prove database rollback. **F02.4/F02.COMPLETE remain unchecked.** No invitation/onboarding token was introduced; invite expiry/replay tests are not applicable to this identity-bound design.

**F03 — credential-free user responses and reads**

- [x] Replaced the four direct user response paths with `UserResponse`: `/users/getUser`, `/users/getUserDetails/{userName}`, user lists and user search. Existing public profile fields and `passwordResetRequired` are preserved; credentials are absent from the DTO.
- [x] Added `@JsonIgnore` and OpenAPI exclusion to the credential getter, and made the password field transient so Gson also excludes it. Nested/generic user serialization is covered, including when an in-memory `User` deliberately contains a hash.
- [x] `DbUsers.getUser`, details, username/email lookup, list, search and company-user queries now use credential-free projections. Only `getUserForAuthentication` selects the stored hash; login/JWT user-detail loading and old-password verification explicitly use it.
- [x] Removed raw database constraint details from client errors and their credential-bearing exception logging. Stable error status/code/message remain. Removed the unused raw-detail helper. This also addresses the confirmed row-detail exposure overlapping F13; broader Phase 5 review remains scheduled.
- [x] Verified the real MVC/security flow, configured JSON responses, nested Jackson/Gson output, safe constraint errors and OpenAPI contract. A real H2/JDBC repository test proves normal lookups return null credentials, login verification retains the hash, wrong old passwords fail, and successful password changes store the new hash.

**Verification and supporting fixes**

| Check | Result | Evidence |
|---|---|---|
| Initial identity/response regressions | 38 passed | `target/phase3-identity-tests.log` |
| Expanded targeted run | 60 passed, zero failures/errors/skips | `target/phase3-final-targeted.log` |
| Final full default suite, including the additional username regression | **1,571 passed**, zero failures/errors/skips | `target/phase3-final-suite.log` |
| Test added elsewhere in the workspace during the full run | **20 additional `PosDeviceServiceTest` tests passed** in a separate run; the file was preserved | `target/phase3-added-test.log` |
| Real repository credential test | Passed; exercises actual repository and production password encoder, not mocks | `UserCredentialRepositoryTest` class report |
| PostgreSQL signup/ownership/concurrency acceptance | **4 skipped, 0 executed** because Docker has no available engine. The report gate rejects this result | `target/phase3-postgres.log`, `target/phase3-postgres-gate.log` |
| Required resource-suite inventory | Still matches the manifest and CI matrix | `scripts/verify_test_reports.py --group postgres --inventory-only` |
| Source provenance | Source hashes for the full-run snapshot and final inputs, against base `0924792f6938aac8bc2b5a8739ad8ae6c26b5e1a` plus existing working changes | `target/phase3-full-run-source-manifest.json`, `target/phase3-source-manifest.json` |

The final full build used JDK 21, 1,390 main source files and 316 test source files in `target/phase3-validation`. The subsequently added offline-device test was compiled and run separately. Reports remain in `target/phase3-validation/target/surefire-reports`. No tests or assertions were disabled to obtain these results.

Two supporting issues were corrected during verification:

- The standalone registration security fixture was entering other application contexts because this application's custom component scan also discovers test configuration. It now has a dedicated profile, and the credential repository test explicitly selects the production repository/password encoder.
- The current payroll state-machine test exposed `Set.of(...).contains(null)` throwing a server error. A null check now returns the existing `PAYROLL_RUN_NOT_EDITABLE` conflict. The editable states and payment calculations are unchanged; this does not close the Phase 4 payroll concurrency finding.

**Remaining Phase 3/release checkboxes**

- [ ] Apply and verify V221 through Flyway in disposable PostgreSQL before considering rollout. Historical duplicate remediation and production deployment are not authorized outcomes claimed by this record.
- [ ] Complete the F01/F02 PostgreSQL acceptance and F07 executed CI evidence.
- [x] **Next implementation: F04** taken up in the 13 September batch below; local implementation added, PostgreSQL acceptance remains open.
- [ ] Then implement **F05** permanent SQL tenant isolation and **F09** encryption-key validation/rotation. Neither is marked fixed or contained by this batch.

#### F04 — Enforce token revocation and forced password reset · P1

**Main code:** `JwtUtil`, `JwtRequestFilter`, authentication/password services, `DbUsers`. **Depends on:** F01/F02 identity rules and F06/F07.

- [x] **F04.1** Define token invalidation events and compatibility for already issued JWTs; choose a session/credential version or valid-after mechanism.
- [x] **F04.2** Add required fields/defaults/backfill through Flyway, with an explicit migration and token-rollout policy that cannot silently keep legacy tokens valid indefinitely.
- [x] **F04.3** Issue and validate token state on every authenticated request; atomically invalidate it on password reset/change and selected sensitive account changes.
- [x] **F04.4** Restrict reset-required users to the minimum password-change/recovery APIs in the backend and verify usable recovery paths.
- [ ] **F04.5** Verify pre-reset token rejection, version changes across instances, expired/legacy tokens, forced-reset restrictions and successful password recovery; document any shorter access-token/refresh policy chosen.
- [ ] **F04.COMPLETE** Reset immediately prevents old-token business access and forced reset is enforced server-side.

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace | Migration: V222 prepared, not applied | Test evidence: F04 execution record below | Completed: F04.1–F04.4, local regression coverage | Deployment: not performed | Blocker/notes: real PostgreSQL acceptance requires Docker/CI; coordinated rollout requires fresh sign-in.

### Phase 3 execution — F04, 13 September 2026

**Status: F04 implementation and local regression validation complete; PostgreSQL acceptance and deployment remain open. F04.5 and F04.COMPLETE stay unchecked until real PostgreSQL acceptance passes.** Earlier ratings are the original audit baseline, not post-deployment scores.

- [x] Add `V222__user_credential_version.sql`: `public.users.credential_version BIGINT NOT NULL DEFAULT 0`, with a nonnegative constraint and automatic default backfill for existing accounts. Production schema changes use Flyway only; H2's isolated test schema mirrors the field.
- [x] Bind JWTs to both the persisted user ID and credential version. The authentication lookup loads password, role, version and reset flag together. Every bearer request reloads authoritative account state; no local revocation cache is used. Deleted/recreated accounts, changed roles and changed versions fail validation.
- [x] Increment the version in the same SQL statement as password changes, administrator resets, reset-flag updates, public account role changes, branch changes and BCrypt rehash upgrades. Self-service password updates compare the previously read version and user ID; BCrypt upgrades compare the old hash and version, preventing stale writes from undoing resets.
- [x] Issue tokens from the principal that passed authentication. Do not reload newer credentials after authentication: doing so could authorize an old-password login with a concurrent reset's new version. Successful BCrypt upgrades return their new version without a second lookup.
- [x] Enforce `PASSWORD_RESET_REQUIRED` on authenticated business requests, including public signup/onboarding requests carrying a valid restricted token. Allow only POST `/authenticate`, PUT `/users/resetPassword/{userName}` and existing public health checks. Password changes enforce exact self identity and the current password without requiring tenant membership or profile capability. The recovery token is revoked after the change; sign in with the new password.
- [x] Add regression coverage for legacy/expired JWTs, a second verifier instance, recreated identities, forced reset and recovery, credential writes, stale BCrypt upgrades, login snapshot issuance and a reset interleaved with password verification.
- [ ] Execute the Flyway/PostgreSQL acceptance case in `PublicRegistrationPostgresTest`, including real HTTP recovery and independent user-details service instances reading shared state. This is already in the required PostgreSQL CI suite; skipped tests must fail the existing report gate.
- [x] Complete the full regression run: 1,669 tests passed, zero failures, errors or skips (`target/f04-final-suite.log`).
- [ ] Release: apply Flyway V222 before starting the new build, drain/replace every old application instance, then verify old-token rejection and recovery against the deployed service. All existing claimless tokens require sign-in. Do not run a prolonged mixed-version rollout: old instances do not enforce these rules. Reverting to the old verifier restores the old vulnerability; use a forward fix if possible.

**Token policy:** existing configured access-token lifetime (default three days) is unchanged; no refresh-token flow was introduced. Revocation is checked against the database on every new authenticated request. Requests already authorized before a reset, and established long-lived streams, are not retroactively cancelled; stream/session cleanup remains under I02. Direct SQL maintenance outside these repository methods must also increment the version when changing credential state.

**Evidence:** `target/f04-targeted.log`: 41 targeted tests passed. `target/f04-final-suite.log`: all 1,669 default-suite tests passed, including the final login-snapshot and interleaved-reset regressions. `target/f04-postgres.log`: five tests skipped, zero executed because Docker's engine pipe is unavailable. `target/f04-postgres-gate.log`: gate exit 1 correctly rejects every skip. PostgreSQL required-suite inventory verification passed (eight classes). `target/f04-final-source-manifest.json` records the final frozen validation inputs; F04 implementation files match that copy. No application-database migration, deployment, commit or push performed.

**Ancillary regression fix:** the first full run (`target/f04-full-suite.log`) exposed two existing sales-date whitespace failures. `SalesAnalyticsService` now trims the three date inputs before validation, matching its existing query normalization while preserving invalid/null date rejection. Both existing tests pass in the final full run. Other concurrent workspace changes were preserved.

**Next implementation:** F05 generated-SQL tenant isolation; retain the outstanding PostgreSQL/CI release gates from earlier phases.

#### F05 — Make generated SQL tenant-safe · P1, conditional exposure

**Main code:** `AiSqlValidator`, `AiSqlAgentService`, `AiSqlExecutor`, SQL catalog and production feature settings. **Depends on:** F06/F07; align with F01 tenant rules.

- [ ] **F05.1** Verify generated SQL is disabled in each relevant deployed profile and document containment; keep it disabled until the permanent solution passes.
- [x] **F05.2** Select a server-compiled structured query design or restricted tenant-scoped views/RLS; document how every joined/nested relation is isolated.
- [ ] **F05.3** Replace textual parameter-presence checks with enforced row scope; restrict database privileges and retain table restrictions, sensitive-field protection, timeout and row limits. Use Flyway for any DB changes.
- [x] **F05.4** Verify projection-only parameters, string literals, `OR` bypasses, aliases, joins, subqueries and foreign schema references cannot bypass company/branch isolation.
- [ ] **F05.5** Run real two-tenant/branch tests that prove zero foreign rows and exercise the model-to-validator-to-executor path; document a controlled enablement/re-disable procedure.
- [ ] **F05.COMPLETE** Permanent isolation controls pass; leaving the feature disabled is recorded as containment, not a completed implementation.

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace | Test evidence: F05 execution record below | Completed: F05.2/F05.4 and compiler/access-control implementation | Deployment/feature state: repository default disabled; deployed state unverified | Blocker/notes: 1,747 local tests passed; PostgreSQL and database-role/deployed-setting acceptance pending.

### Phase 3 execution — F05, 13 September 2026

**Status: server-owned report implementation and local validation complete. Deployed flag verification, database privileges and PostgreSQL acceptance remain open, so F05.COMPLETE stays unchecked.** Original ratings remain the audit baseline.

- [x] Default structured reports to disabled in `AiProperties` and both base/production configuration. Bind the documented `vls.ai.sql-agent.enabled` nested property correctly; retain the production opt-in guard. Recheck AI enabled, business tools enabled and report enabled before both model planning and database execution.
- [x] Replace model-generated SQL with `AiSqlPlan(report, limit)`. Accept only `BRANCH_STOCK`, `LOW_STOCK` and `IN_STOCK_PRODUCT_COUNT`, plus an integer limit from 1 to 50. Reject raw SQL, unknown report IDs, additional properties, scope overrides and unsupported report requests. The old SQL string executor entry point is removed.
- [x] Compile all SQL on the server. Both joined relations use the authenticated company's validated numeric schema; the stock relation always has a bound branch predicate. The product join returns only products with a stock row in that branch. Explicit projections exclude credentials and owner details. No model-defined identifiers, functions, joins, subqueries, filters, expressions or ordering reach JDBC. The former broad schema catalog is no longer supplied to the model on this path.
- [x] Require branch membership, verify the branch's recorded company and enforce `inventory.item.read` before planning and again before execution. Retain read-only transactions; cap query timeout at five seconds and returned rows at the lower of the configured maximum and the validated report limit.
- [x] Test old projection/literal/OR scope bypasses, aliases and foreign joins, subqueries, wildcard/sensitive-row reads and side-effect function attempts: all are rejected as unsupported plans. Test scoped joins, aggregates, low-stock filtering, limits and model summary inputs against overlapping product IDs in two tenant schemas and multiple branches.
- [x] Register `AiSqlReportPostgresTest` in the mandatory PostgreSQL test gate (now nine required classes). It shares the H2 model-to-JDBC contract and uses a Flyway-only disposable fixture. Fixtures deliberately include foreign-branch, foreign-tenant and sensitive values; they are not production provisioning migrations.
- [x] Complete the full backend regression run: 1,747 tests passed with zero failures, errors or skips (`target/f05-full-suite.log`).
- [ ] **F05.1 operational remainder:** inspect effective settings on every deployed instance. Repository defaults do not prove production state; no deployed configuration was read or changed in this batch.
- [ ] **F05.3 operational remainder:** verify/restrict the configured database account's grants before enabling reports. Execution still uses the application datasource; a dedicated least-privilege database role was not provisioned or validated. Any required grant/schema change must use a reviewed Flyway migration. The fixed-query compiler removes arbitrary SQL from this path but does not constitute database-role isolation.
- [ ] **F05.5 acceptance:** execute the nine PostgreSQL report-contract cases on Docker/CI; require zero skipped/failing cases. This tests actual PostgreSQL queries with disposable schema fixtures, not a production deployment or complete tenant-provisioning lifecycle.
- [ ] Enable only after PostgreSQL acceptance, deployed authorization checks and database-role review pass: set the canonical report flag and existing production opt-in deliberately, then verify supported reports using separate tenant/branch accounts. Re-disable by clearing `VLS_AI_SQL_AGENT_ENABLED` and restarting all instances; verify direct calls are denied. Do not restore the legacy raw-SQL executor as a rollback.

**Supported scope:** this release deliberately limits the former arbitrary-query feature to the three inventory reports above. Finance, HR, customer and other ad-hoc SQL requests are unsupported through this path; existing dedicated business tools remain separate. Adding a report requires a server-owned query, explicit capability/scope rules and isolation regression coverage.

**Evidence:** `target/f05-initial.log`: 29 tests passed. `target/f05-targeted.log`: 36 tests passed before the final two revocation-during-planning checks. `target/f05-full-suite.log`: all 1,747 default-suite tests passed, including nine database report-contract cases and 23 structured-plan cases. `target/f05-postgres.log`: all nine PostgreSQL cases skipped because Docker's engine is unavailable; `target/f05-postgres-gate.log`: exit 1 correctly rejects every skip. Required PostgreSQL inventory verification passed for nine classes; five Python gate tests passed. `target/f05-source-manifest.json` records full-suite source inputs and matches the workspace. No production database changes, deployment, commit or push performed.

**Next implementation:** F09 WhatsApp encryption-key validation and rotation compatibility. F05 production containment, least-privilege review and PostgreSQL acceptance remain release gates.

#### F09 — Require and rotate WhatsApp encryption keys safely · P1, conditional exposure

**Main code:** `WhatsAppTokenEncryptionService`, `WhatsAppProperties`, production validator. **Depends on:** F06/F07; deployment secret availability for rollout.

- [x] **F09.1** Define accepted key encoding/byte length and integration-disabled behavior; remove production fallback-key acceptance without exposing secret values.
- [x] **F09.2** Fail startup or disable token storage explicitly when enabled integration configuration lacks a valid key; cover production and non-production behavior deliberately.
- [ ] **F09.3** Determine whether existing ciphertext needs legacy decryption during rotation; introduce key identifiers through Flyway if stored metadata changes, and plan bounded re-encryption and recovery.
- [ ] **F09.4** If fallback use is confirmed, rotate affected provider credentials through an authorized operational process; record completion without copying tokens into this file.
- [ ] **F09.5** Verify missing/invalid-key rejection, round-trip, tamper rejection, legacy compatibility/rotation and safe error logging.
- [ ] **F09.COMPLETE** Token storage requires a valid secret and existing-token migration/rotation is resolved with evidence.

**Record:** Owner: Codex/local implementation | Commit/PR: uncommitted workspace | Test/rotation evidence: F09 execution record below | Completed: F09.1/F09.2 and local compatibility implementation | Deployment: not performed | Blocker/notes: 1,878 local tests passed on final rerun; deployed inventory, provider rotation and PostgreSQL acceptance remain open.

### Phase 3 execution — F09, 22 September 2026

**Status: key-validation, rotation-compatibility implementation and local validation complete. Deployed key/ciphertext inventory, PostgreSQL acceptance and operational credential rotation remain open.** F09.COMPLETE is not a deployment claim.

- [x] Remove built-in fallback keys and silent truncation from new encryption. Enabled token encryption requires exactly 32 bytes, supplied as UTF-8 text or `base64:` followed by standard Base64 of 32 private key bytes. Known historical fallback key bytes are rejected in either encoding. Generate a random private key in the deployment secret store; length validation alone does not establish entropy.
- [x] Add explicit `VLS_WHATSAPP_ENCRYPTION_ENABLED` / `vls.whatsapp.encryption-enabled`, default false in all profiles. Enabled configuration with a missing/invalid current or configured legacy key fails bean initialization. Disabled configuration starts without keys but rejects non-null token encryption/decryption with `WHATSAPP_ENCRYPTION_DISABLED` (503), and settings enablement/new-token writes fail before persistence. Existing settings remain readable without decrypting stored credentials and show effective enabled=false.
- [x] Write `v1:<key-id>:<payload>` envelopes using AES-256-GCM, a fresh 12-byte random IV and authenticated version/key-ID header. The key ID is a non-secret SHA-256 fingerprint prefix; the payload contains IV and authenticated ciphertext. Existing `access_token_encrypted TEXT` from Flyway V105 already holds this envelope, so no schema change or separate metadata migration is needed.
- [x] Read historical unversioned IV/ciphertext using an explicitly configured current or legacy key. `VLS_WHATSAPP_LEGACY_ENCRYPTION_KEY` is optional and read-only: raw legacy keys reproduce the former first-32-byte behavior; Base64 legacy keys must decode to exactly 32 bytes. Versioned old ciphertext selects the configured legacy key by its authenticated identifier. Unknown identifiers, malformed input, tampering and header stripping fail closed. Known built-in keys cannot be enabled even as legacy keys; affected provider credentials must be replaced.
- [x] Add one-token re-encryption and upgrade old ciphertext during an authorized settings save. The save is transactional and locks an existing settings row before reading/re-encrypting/upserting, so another settings save cannot replace a token between that read and write. No read endpoint silently rewrites tokens and no automatic whole-database migration runs. Failed decryption occurs before the write; transaction rollback protects the save.
- [x] Remove crypto exception logging/causes that could expose inputs, and exclude both configured keys from `WhatsAppProperties.toString()`. Tests cover round trips including Unicode and empty tokens, fresh IVs, strict key validation, known-key rejection, tamper/wrong-key rejection, legacy formats, key retirement, safe settings behavior and startup in prod/dev profiles.
- [x] Register `WhatsAppSettingsRotationPostgresTest` in the mandatory PostgreSQL gate (ten required classes). It exercises the existing V105 text column, transaction rollback and persisted ciphertext readability after legacy-key retirement.
- [x] Complete the full backend regression rerun: 1,878 tests passed, zero failures, errors or skips (`target/f09-final-suite.log`).
- [ ] **F09.3 operational remainder:** inventory deployed key formats and stored ciphertext versions without exporting secrets. Confirm which historical derivation was used; do not assume a prior built-in key could never have produced ciphertext. Compatibility tests do not establish which key a deployment actually used.
- [ ] **F09.4 operational remainder:** if built-in-key use or exposure is confirmed, obtain replacement provider access tokens through the authorized provider workflow and save them under a new private key. No provider credentials have been accessed or rotated in this batch.
- [ ] **F09.5 acceptance:** run PostgreSQL persistence/rollback acceptance on Docker/CI and verify production secret delivery and compatibility on an authorized staging copy. Docker unavailability is not successful database acceptance.
- [ ] Roll out the new writer/reader to every instance together; older binaries cannot read v1 envelopes. Provision the private current key and encryption-enabled flag explicitly. Where needed, temporarily retain one privately configured legacy key for reads. Avoid simultaneous old/new writers.
- [ ] Migrate in bounded company batches through authorized settings saves; verify each result under the new key, record only company IDs/status/key IDs, and keep an encrypted backup plus the old private key for recovery until all records and rollback requirements are accounted for. Retry failed rows without logging ciphertext or plaintext. Remove the legacy key only after all required ciphertext and backup-retention checks pass. To stop sends/storage, clear the encryption-enabled flag and restart all instances; do not restore a known fallback key.

**Compatibility:** standard Base64 `base64:` is an explicit new configuration encoding; for historical literal keys that begin with that prefix, operators must supply Base64 of the actual legacy 32-byte derived key. Current-key inputs are never truncated. Legacy support is for controlled migration, not new encryption with an old key. Data written in the new format requires this reader; an application rollback must preserve compatible decryption support.

**Evidence:** `target/f09-targeted.log`: 39 tests passed. `target/f09-final-targeted.log`: 43 tests passed (40 WhatsApp tests plus the three scheduler tests). `target/f09-final-suite.log`: all 1,878 default-suite tests passed. The disabled-encryption send guard is verified to reject before pending-log writes or provider calls. `target/f09-postgres.log`: one persistence/rollback test skipped, zero executed because Docker's engine is unavailable; `target/f09-postgres-gate.log`: exit 1 correctly rejects that skip. Mandatory inventory verified for ten PostgreSQL suites; five Python gate tests passed. `target/f09-final-source-manifest.json` records final validation inputs and matches the workspace. No production database changes, provider operations, deployment, commit or push performed.

**Intermittent test recorded:** the initial full run (`target/f09-full-suite.log`) had 1,876 passing tests and one failure in `NotificationTaskSchedulerDisabledTest.eventDrivenWorkerDrainsParksAndRearmsFromRedisSignal`, waiting for FANOUT to park within two seconds. It passed in isolation and in the final full rerun. No notification-scheduler implementation or assertion was changed for F09; the initial failure remains recorded for follow-up rather than being treated as a proven scheduler fix.

**Next implementation:** Phase 4 / F08, POS money and actor invariants. Outstanding PostgreSQL and operational rollout gates from earlier phases remain open.

### Phase 4 — High: financial correctness and availability

#### F08 — Enforce POS money and actor invariants · P1

**Main code:** `OrderController`, `CreateOrderRequest`, `OrderService`, `PosSalePostingService`, `DbPosOrder`. **Depends on:** F01 and F06/F07.

- [ ] **F08.1** Define currency units, precision, rounding and the relationship between line totals, discounts, loyalty, paid amount, credit and refunds; document current API compatibility.
- [ ] **F08.2** Derive cashier/audit identity from authentication; make any delegated sale operation an explicit authorized action.
- [ ] **F08.3** Calculate and validate authoritative totals/cost-based income on the server; authorize/audit price overrides and reject inconsistent client totals. Preserve sale idempotency and shift validation.
- [ ] **F08.4** If monetary storage types or constraints change, migrate and backfill through Flyway with reconciliation evidence; avoid silent reinterpretation of existing integer amounts.
- [ ] **F08.5** Verify tampered totals/income/cashier, rounding, discounts, credit/partial payment, refund limits, serialized stock and duplicate/offline submissions remain financially consistent.
- [ ] **F08.COMPLETE** Persisted sale values and actor identity are server-validated and the POS/finance regression suite passes.

**Record:** Owner: ___ | Commit/PR: ___ | Test/reconciliation evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### F10 — Prevent concurrent or repeated payroll overpayment · P1

**Main code:** `PayrollPaymentService`, `DbPayroll`, payroll payment requests and migrations. **Depends on:** F06/F07.

- [ ] **F10.1** Define one locking/order strategy for employee payment and bulk payment; include run state and all affected salary lines.
- [ ] **F10.2** Use locked reads or conditional atomic balance updates and check every affected-row/version result; throw a conflict so payment and posting writes roll back together.
- [ ] **F10.3** Add tenant-scoped payment idempotency with a uniqueness constraint via Flyway; distinguish replay of the same payload from reuse with a different amount/target.
- [ ] **F10.4** Verify employee-versus-employee and employee-versus-bulk races on PostgreSQL, stale run versions, partial payments and retries after an ambiguous response.
- [ ] **F10.5** Reconcile payment lines, remaining salary, payroll status and finance postings after success and forced rollback; prove paid totals never exceed the obligation.
- [ ] **F10.COMPLETE** Concurrency and replay cannot create excess payment records or leave inconsistent projections/postings.

**Record:** Owner: ___ | Commit/PR: ___ | Migration: ___ | Test evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### F11 — Bound payment provider work and recover uncertain attempts · P1

**Main code:** `PayMobService`, `FawryPayService`, checkout outbox processor/hydrator and provider configuration. **Depends on:** F06/F07.

- [ ] **F11.1** Define connect/read/overall request budgets, provider concurrency limits and expected pending/error responses.
- [ ] **F11.2** Configure bounded HTTP clients and prevent sequential checkout hydration from exceeding the overall request budget; preserve the existing short invoice transaction/outbox boundary.
- [ ] **F11.3** Handle timeout/cancellation as potentially uncertain provider success; use stable provider references and safe reconciliation rather than blind payment creation retries.
- [ ] **F11.4** Verify slow connection/read, timeout after provider acceptance, malformed/error responses, retry exhaustion and unrelated request responsiveness with controlled provider stubs.
- [ ] **F11.5** Add operational evidence for stuck/uncertain attempt detection and a documented recovery procedure; preserve signature/amount validation and duplicate settlement protection.
- [ ] **F11.COMPLETE** Provider stalls return within the chosen budget and recovery cannot duplicate financial settlement.

**Record:** Owner: ___ | Commit/PR: ___ | Test evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

### Phase 5 — Medium: hardening

#### F12 — Complete Flyway-owned provisioning · P2

**Main code:** `DbCompany`, `DbBranch`, compatibility initializer, Flyway configuration and migrations. **Depends on:** F07; coordinate with migrations introduced by earlier packages.

- [ ] **F12.1** Inventory production runtime DDL and distinguish it from H2-only test setup and calls to Flyway-maintained provisioning functions.
- [ ] **F12.2** Move independently maintained Java schema definitions into new Flyway migrations and one authoritative new-tenant provisioning mechanism.
- [ ] **F12.3** Disable routine automatic repair; retire unnecessary compatibility mutations after proving equivalent migration coverage. Keep applied migration checksums immutable.
- [ ] **F12.4** Define branch archival/deletion retention and recoverability; replace uncontrolled table-drop behavior with the agreed Flyway-owned mechanism where schema changes are required.
- [ ] **F12.5** Verify fresh database, upgraded database and tenant created after upgrade have equivalent objects/constraints; run drift and rollback/forward-recovery checks.
- [ ] **F12.COMPLETE** PostgreSQL schema definitions and required changes have one Flyway-owned source of truth.

**Record:** Owner: ___ | Commit/PR: ___ | Migrations: ___ | Test evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### F13 — Sanitize public error details · P2

**Main code:** `GlobalExceptionHandler`, public error DTOs and constraint/error mappings. **Depends on:** F06/F07.

- [ ] **F13.1** Identify response paths returning database/parser causes or rejected payload content.
- [ ] **F13.2** Map known constraint failures to stable safe messages; use a generic fallback and correlation ID while retaining protected diagnostic logs.
- [ ] **F13.3** Verify unique-key, foreign-key, check-constraint and malformed-body errors retain useful status/codes without SQL, hashes, tokens or row contents.
- [ ] **F13.COMPLETE** Public error responses are safe and existing client-facing error contracts are documented.

**Record:** Owner: ___ | Commit/PR: ___ | Test evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### F14 — Validate actual uploaded proofs · P2

**Main code:** reconciliation upload/attachment services, `S3StorageService`, upload lifecycle. **Depends on:** F06/F07; controlled object-storage test environment for final verification.

- [ ] **F14.1** Select storage-enforced conditions or a staging/finalization flow supported by the configured storage provider; define the actual size/type and quota rules.
- [ ] **F14.2** Verify object length, content signature/type and tenant/key ownership before attaching a proof; do not trust client-declared metadata.
- [ ] **F14.3** Prevent replacement after validation through an immutable final key/version or equivalent mechanism; expire/quarantine rejected and orphaned uploads.
- [ ] **F14.4** Verify oversized upload after a small declaration, wrong content type, foreign key attachment/download, missing object and replacement races.
- [ ] **F14.COMPLETE** Only validated tenant-owned objects can become accepted finance proofs.

**Record:** Owner: ___ | Commit/PR: ___ | Storage/test evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### F15 — Make production failures visible · P2

**Main code:** production logging/health configuration, metrics and operational runbooks. **Depends on:** F11 for provider signals; align with I05 load/availability goals.

- [ ] **F15.1** Define useful security/operational event categories, retention/access rules and redaction; enable relevant warnings without restoring excessive per-request payload logging.
- [ ] **F15.2** Expose DB-dependent recent-success/error and backlog signals or bounded synthetic checks while keeping liveness independent and respecting quiet hours.
- [ ] **F15.3** Define actionable alerts for provider stalls, database failures, authorization anomalies and aging queues, with an owner and recovery instructions.
- [ ] **F15.4** Verify induced failures appear in the selected monitoring environment, sensitive values stay absent and expected DB sleep does not trigger restart loops.
- [ ] **F15.COMPLETE** Operators can detect and diagnose the reviewed failure modes with recorded monitoring evidence.

**Record:** Owner: ___ | Commit/PR: ___ | Alert/dashboard evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### F16 — Harden login throttling across proxies and instances · P2

**Main code:** `AuthenticateController`, `LoginAttemptService`, trusted-proxy configuration. **Depends on:** F06/F07; actual proxy/topology information for deployment verification.

- [ ] **F16.1** Document the trusted proxy chain and direct-origin access policy; use client addresses only from a verified boundary.
- [ ] **F16.2** Reject/ignore untrusted forwarded headers and configure the edge to strip/rewrite them consistently.
- [ ] **F16.3** Use shared atomic counters or verified edge enforcement for multi-instance deployment; define restart/outage behavior and safe successful-login counter reset semantics.
- [ ] **F16.4** Verify forged header values, repeated attempts across instances, IPv4/IPv6 forms, restarts and limiter-backend failure without disabling username protection.
- [ ] **F16.COMPLETE** Effective throttling is consistent with the deployed topology and cannot be changed by caller-controlled forwarding headers.

**Record:** Owner: ___ | Commit/PR: ___ | Test/proxy evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

### Phase 6 — Improvements from a working backend toward a strong backend

These packages cover the advice in the section ratings beyond F01–F16. They strengthen existing functionality; they are not additional confirmed defects. Prioritize them after high-risk remediation, except when a package supplies evidence required for an earlier fix or release.

#### I01 — Prove inventory consistency and reconcile legacy writers

**Depends on:** F07, F08 and F12 for affected flows.

- [ ] **I01.1** Map legacy/current stock writers to the authoritative ledger and document the retirement/feature-flag criteria for each legacy path.
- [ ] **I01.2** Verify concurrent last-unit sales, duplicate serialized-unit use, adjustments, returns and posting rollback on PostgreSQL.
- [ ] **I01.3** Reconcile ledger, balances, serialized state and finance projections; define alert/repair handling for mismatches without manual schema/data patches outside the approved migration process.
- [ ] **I01.COMPLETE** Recorded concurrency and reconciliation evidence demonstrates consistent stock and safe legacy-writer retirement decisions.

**Record:** Owner: ___ | Commit/PR: ___ | Evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### I02 — Prove offline-sync and notification recovery

**Depends on:** F04, F07 and F15.

- [ ] **I02.1** Verify duplicate/out-of-order sync, worker crash after claim, lease/recovery behavior and competing workers without duplicate posting.
- [ ] **I02.2** Verify ticket expiration/single use, user/company/session mismatch, capability revocation and stream cleanup; align session behavior with F04.
- [ ] **I02.3** Exercise provider retry/backoff, queue retention and poison-message recovery; document enabled worker flags per environment and meaningful backlog alerts.
- [ ] **I02.COMPLETE** Offline and notification recovery paths have passing evidence and a usable recovery runbook.

**Record:** Owner: ___ | Commit/PR: ___ | Evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### I03 — Verify every report definition and API contract

**Depends on:** F07 and relevant F03/F08/F12 contract/schema changes.

- [ ] **I03.1** Execute all report definitions against fresh and upgraded tenant fixtures; verify schemas, branch scope, date boundaries and representative empty/large datasets.
- [ ] **I03.2** Verify query timeout/row limits, audit isolation and freshness/drift behavior remain intact, including report failure during concurrent writes.
- [ ] **I03.3** Regenerate endpoint/OpenAPI artifacts, review changes against the stored contract and document intentional compatibility/deprecation decisions.
- [ ] **I03.COMPLETE** Report definitions execute successfully and the API contract matches the implemented revision.

**Record:** Owner: ___ | Commit/PR: ___ | Evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### I04 — Add supply-chain and secret scanning

**Depends on:** F06/F07 CI foundation.

- [ ] **I04.1** Add dependency, container and repository/secret-history scanning suitable for the build; generate an SBOM for the packaged artifact.
- [ ] **I04.2** Triage actionable results with package/path/version evidence; upgrade and regression-test affected dependencies, and route confirmed secret exposure through credential rotation.
- [ ] **I04.3** Define release failure policy and documented, expiring exceptions with owners; retain scan/SBOM evidence for the exact artifact.
- [ ] **I04.COMPLETE** Automated scans run in CI and actionable findings are resolved or explicitly tracked with time-bound decisions.

**Record:** Owner: ___ | Commit/PR: ___ | Scan/SBOM evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### I05 — Establish performance budgets and tune from measurements

**Depends on:** F08, F11, F15 and representative disposable/staging data.

- [ ] **I05.1** Define expected concurrency/data volume and measurable latency, error, resource and queue-age targets before changing pool/cache limits.
- [ ] **I05.2** Run mixed POS, reporting, import and SSE workloads; measure p95/p99 latency, pool wait, CPU, heap/direct memory and queue age.
- [ ] **I05.3** Optimize demonstrated bottlenecks with bounded queries, indexes through Flyway, caching or execution limits; rerun the affected workload and compare results.
- [ ] **I05.4** Verify cold start, overload rejection, gradual recovery and graceful shutdown without lost/duplicate financial work.
- [ ] **I05.COMPLETE** The backend meets recorded workload targets or has explicit, quantified capacity limits and deployment settings.

**Record:** Owner: ___ | Commit/PR: ___ | Workload/results: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### I06 — Measure coverage and protect high-risk behavior

**Depends on:** F06/F07 and the relevant completed remediation packages.

- [ ] **I06.1** Produce a current JaCoCo baseline covering the intended unit/integration executions; review exclusions and record exactly what the measurement includes.
- [ ] **I06.2** Prioritize uncovered decisions in tenant access, password/session lifecycle, payroll/payment concurrency, POS/inventory and migrations; add behavior-focused negative/failure tests.
- [ ] **I06.3** Introduce a sustainable coverage/regression gate based on the measured baseline, with no test skipping or broad exclusions merely to pass it.
- [ ] **I06.COMPLETE** CI publishes current coverage and guards the critical behaviors rather than relying on a test-file count.

**Record:** Owner: ___ | Commit/PR: ___ | Coverage/evidence: ___ | Completed: ___ | Deployment: not applicable | Blocker/notes: ___

#### I07 — Prove deployment and restore readiness

**Depends on:** F07, F12, F15 and available deployment/backup infrastructure.

- [ ] **I07.1** Require passing release jobs before promoting the exact built artifact; record configuration/feature-flag changes and Flyway execution ownership.
- [ ] **I07.2** Verify production startup rejects unsafe configuration, and exercise restart, graceful shutdown, migration failure and recovery in a controlled environment.
- [ ] **I07.3** Define recovery-time/data-loss targets and backup ownership; restore PostgreSQL and required object data to an isolated environment and verify tenant/financial consistency.
- [ ] **I07.4** Document backward-compatible application rollback versus forward database recovery; perform a staging release check without treating local verification as production deployment.
- [ ] **I07.COMPLETE** Release, rollback/forward-recovery and backup restoration have recorded evidence and assigned operational ownership.

**Record:** Owner: ___ | Artifact/commit: ___ | Restore/release evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

#### I08 — Improve documentation and reduce maintenance risk

**Depends on:** stabilized APIs/configuration and I06 evidence before substantial refactoring.

- [ ] **I08.1** Replace the one-line README with a maintained entry point for JDK/Maven setup, test commands, configuration-key names, Flyway rules and module/operations documents.
- [ ] **I08.2** Document API compatibility/deprecation, tenant provisioning, feature flags, security operations, payment uncertainty, payroll recovery and backup/restore ownership.
- [ ] **I08.3** Select the largest/high-change services for incremental separation of responsibilities; preserve behavior/contracts and avoid a broad rewrite during remediation.
- [ ] **I08.4** Verify documented setup/recovery instructions against a clean environment and relevant existing regression tests after each refactor.
- [ ] **I08.COMPLETE** A new maintainer can build, test, operate and locate recovery procedures, with focused refactors backed by behavior evidence.

**Record:** Owner: ___ | Commit/PR: ___ | Documentation/verification evidence: ___ | Completed: ___ | Deployment: ___ | Blocker/notes: ___

### Phase 7 — Preserve good controls and reassess

#### G01 — Preserve strengths and record the new assessment

**Depends on:** completed applicable remediation/improvement packages. Existing strengths are not automatically checked as newly verified.

- [ ] **G01.1** Confirm BCrypt-only authentication, signed token validation, authoritative tenant checks, production CORS/secret validation and disabled unsafe defaults remain intact after changes.
- [ ] **G01.2** Confirm webhook signatures/amounts, invoice/payment idempotency, balanced journals, stock ledger consistency and atomic receipt numbering remain intact.
- [ ] **G01.3** Confirm reporting read-only/time/row boundaries, notification tickets, worker claims/backoff and bounded cache/quiet-hour behavior remain intact.
- [ ] **G01.4** Record each package's actual completion/mitigation/deployment status and evidence; list unresolved dependencies and conditional findings explicitly.
- [ ] **G01.5** Reassess all 18 section ratings using the final revision and new evidence; retain the original review as a dated baseline rather than silently rewriting its findings.
- [ ] **G01.COMPLETE** The final assessment and section 7 release decision are supported by evidence; no unchecked implementation is described as finished.

**Record:** Owner: ___ | Reviewed revision: ___ | Evidence: ___ | Reassessment date: ___ | Deployment: ___ | Remaining work: ___

## 7. Release acceptance checklist

Check these only for the exact release candidate after reviewing package evidence above. Feature containment may satisfy an explicitly conditional release criterion, but does not mark its permanent-fix package complete.

- [ ] Public registration cannot assign privileged role or existing tenant membership.
- [ ] Existing-user company onboarding requires authenticated/verified ownership.
- [ ] No user response serializes passwords or hashes.
- [ ] Password reset revokes existing sessions and enforced reset mode restricts business APIs.
- [ ] Generated SQL remains disabled or passes real two-tenant/branch isolation tests.
- [ ] Production cannot use a fallback integration-encryption key.
- [ ] POS totals/cashier identity are validated and derived server-side.
- [ ] Concurrent payroll payments cannot duplicate or exceed salary obligations; stale updates roll back.
- [ ] Unit tests compile/pass; required `*IT` suites execute rather than skip.
- [ ] Flyway fresh-install and upgrade tests pass against PostgreSQL, including new-tenant provisioning.
- [ ] Payment duplicate, reordered, invalid-signature, wrong-amount and timeout cases have passing evidence.
- [ ] Actual upload sizes/types and safe error responses are verified.
- [ ] Security/availability alerts and a successful backup-restore exercise have documented evidence.

**Review outcome:** Useful backend foundation, but not ready for unrestricted production approval at this snapshot. Prioritize identity boundaries and executable release evidence, then financial invariants and operational recovery. No application fixes or database changes were made as part of this report.



### Startup investigation — V221, 22 September 2026

**Status: real legacy identity conflicts confirmed; policy decided (email stays unique) and the V220.1 correction implemented; dev startup verification pending.** The initial investigation performed no database writes. The supplied dev startup log fails V221 with SQLSTATE P0001 because email duplicates exist. Its transaction rolled back, and a read-only check confirms the latest successful migration is V220; V222 has therefore not run on this database. Security-bean initialization and Tomcat shutdown messages follow from the migration failure.

- [x] Read-only verification against the local PostgreSQL instance identified in the log: zero duplicate username groups; 12 accounts share a blank email; 22 accounts share five nonblank email values (group sizes 2, 3, 13, 2, 2). Some conflicting accounts own companies. No account should be merged/deleted or selected as the email owner by assumption.
- [x] Add `scripts/check-user-identity-conflicts.sql`, an explicit read-only preflight listing conflict groups and affected identities/ownership without passwords or tokens.
- [x] Decide whether email is a shared contact attribute or a unique account identity. **Decision (user, 22 September 2026): email remains a unique account identity, corrected automatically by policy rather than a per-account map.** Blank emails are missing values. For a shared email, a company owner keeps it, otherwise the oldest account (lowest id); the other accounts' emails are cleared with an audit record. Usernames remain the login identity.
- [x] Implement and test the selected correction through Flyway, with migration ordering/history handled explicitly. Added **V220_1__user_email_remediation.sql** (version 220.1: runs after V220 and before V221; V221 is unchanged and still guards). It sets blank or whitespace-only emails to NULL, clears the non-kept shared emails, and records every cleared value in `public.user_email_remediation_log` (reason, original email, keeping account). No account is deleted or merged, and no username, password, role or branch changes. Evidence (sandbox PostgreSQL 16; migration files replayed with psql, one transaction per file, in Flyway version order): V0–V220 applied; a fixture with the same conflict shape (12 blank; groups of 2, 3, 13, 2 and 2, one group with two owners) reproduced the V221 P0001 failure; V220.1, V221 and V222 then succeeded, only `userEmail` values changed, `scripts/check-user-identity-conflicts.sql` reported zero conflicts, and the new index rejected a duplicate email while allowing NULLs. A fresh database applied all 222 migrations with V220.1 as a no-op. Not yet executed through Flyway itself or against the dev database.
- [ ] Verify successful startup and V222 credential-version migration after the approved correction. Do not run disposable integration suites against this application database.

The local dev configuration enables repair-before-migrate. Repair does not resolve data conflicts; the observed failure is not a checksum problem. No repair or migrate command was executed during this investigation.