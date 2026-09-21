# Backend Test Coverage — Gap Analysis & Plan

**Scope:** `valueinsoft-backendv2`
**Status:** **Phases 0–4 complete — every Tier 1 class now has a dedicated test.** Next is Phase 5 (Tier 2). Two items need a decision rather than more tests: the loyalty trust-boundary defect (§0d) and the postable-leaf invariant (§0e), both left unfixed deliberately and pinned by tests that will fail when the behaviour changes.

**Read §0g first.** The Tier 2 pass found a cross-branch write on the repair-ticket endpoints: a shared authorization fallback resolves a null branch to the caller's *own* branch, and `pos.repair.edit` is a **branch-scoped capability granted to `Cashier` by default**, so a cashier in one branch can settle, reverse or close another branch's repair ticket — `closeSlot` deletes its parts rows. No unusual configuration required. Client archive and payroll were checked and are **not** bypasses; both use company-scoped capabilities where a null branch is correct. The general rule, and a mechanical test for it, is in §0g.

**Caveat on this round:** the tests added in Phase 4 (`FinanceJournalService`, `LoyaltyService`, `PayrollStateMachineService`, `BillingInvoicePaymentController`, `FinanceSetupService`, `FinanceProjectionService`) were written and statically reviewed but **have not been run** — the authoring environment could not execute Maven. Given §0's own lesson about what only surfaces at runtime, treat them as unverified until `mvn test` has been through them once.
**Date:** 2026-09-03 (originally 2026-08-28)

---

## 0. How this was measured, and why that matters

By diffing class names against test file names. **There is no coverage tooling in this project** — no JaCoCo, no coverage gate, nothing in `pom.xml` that measures a line. So nobody can currently answer "what is untested" except by the approximate method used here.

Two consequences worth stating before the numbers are trusted:

- **A test file existing does not mean the class is covered.** `SupplierControllerV2HistoryTest` tests history paging on one endpoint, not `SupplierController`. `ClientControllerBoundedLookupTest` tests one lookup bound. `PlatformAdminControllerDetailValidationTest` tests one validation rule. Several classes counted "covered" below have a single narrow test.
- **The reverse is also true.** Some classes without a matching `*Test` are exercised indirectly through integration tests, so the gap list overstates in places.

The first action in this plan is therefore to stop guessing.

### Structural finding: Postgres tests do not run in the default build — **since resolved in CI**

`pom.xml:21-23`:

```xml
<!-- P1-9: Postgres/Testcontainers tests are excluded from the default build (need Docker).
     Run them with: mvn test -Dsurefire.excludedGroups= -Dgroups=postgres -->
<surefire.excludedGroups>postgres</surefire.excludedGroups>
```

An entire tier of integration tests is skipped by default, so a green local `mvn test` proves less than it appears to. This was the plan's original concern and it has been answered: `.github/workflows/ci.yml` now runs a second `backend-integration` job with `-Dsurefire.excludedGroups= -Dgroups=postgres` on `ubuntu-latest`, where Docker is preinstalled for Testcontainers. The exclusion is now a deliberate developer-machine convenience with CI coverage behind it, which is exactly what was asked for. **Open question 1 is closed.**

The local caveat still stands: a developer running `mvn test` is not running the Postgres tier, so anything written against Testcontainers is verified only on push.

### First actual run: what the suite found that review did not

Everything above Phase 4 was written and reviewed without ever being compiled. The first run corrected five things, and the pattern is worth recording because four of them are the same mistake:

| Failure | Cause |
| --- | --- |
| `RuleBasedNarrativeWriterTest` — 9 errors | File declared `package …reporting.narrative` while sitting in `…/reporting/`. Moved into `reporting/narrative/`, which is also where it has to live to reach the package-private `riskLevel`. |
| `PlatformAdminLifecycleServiceTest`, `PlatformAdminFinanceServiceTest`, `PlatformSupportServiceTest`, `PlatformAdminOverviewServiceTest` — `UnfinishedStubbingException`, whole classes | A fixture helper that builds a **mock** was called inside `thenReturn(...)`, so `when()` ran on a second mock while the outer stubbing was still open. Mockito reports this against a later line, which is why it survived review. `TenantConfig`, `Branch` and `PlatformOverviewMetricsSnapshot` are all plain data classes — replaced with real instances, which removes the failure mode rather than working around it. |
| `PlatformAdminMetricsServiceTest.metricsStatusIsGatedOnAdminRead` — NPE | `mock(Environment.class).getProperty(key, Integer.class, 1)` returns `null`, and the service unboxes it in `Math.max`. A bare mock does not model an unconfigured environment; stubbed to return each caller's own default. |
| `PosSalePostingServiceTest` — 10 NPEs | The `LoyaltyService` mock returned `null` from `recordOrderEarn`, which the posting path dereferences. Not a production bug — every `LoyaltyService` return path constructs a record — but the sibling `PosSaleOpenItemsHookTest` passes `null` for the service entirely and so never hit it. |
| `WhatsAppTokenEncryptionServiceTest.aKeyShorterThan…` | A real production bug. See below. |

**The lesson: three of these are invisible to reading and obvious to running.** Nested stubbing and a mock's default `null` both look correct on the page. Compilation would have caught only the first row.

Two failures in the same run are *not* from this work and remain: `PosReceiptNumberingIntegrationTest` calls `pg_advisory_xact_lock`, which H2 does not have, so it needs the `postgres` group and Docker; and the Testcontainers classes skip with `disabledWithoutDocker`.

---

## 0b. Bug found while writing Phase 1 tests

**`OrderService.toOrder` silently dropped the idempotency key.** Fixed in this pass; regression tests in `OrderServiceTest`.

`CreateOrderRequest` accepts, validates and trims `idempotencyKey`. `toOrder` mapped every other field onto the `Order` — loyalty, receivable, paidNow, expectedShiftId — but never called `setIdempotencyKey`. `DbPosOrder.addOrder` guards its entire dedup branch on `order.getIdempotencyKey() != null`, so with null it skipped the lookup, wrote a NULL `idempotency_key` column, and returned `idempotencyHit = false` every time.

Effect: **the POS v2 sale endpoint had no replay protection at all.** Any client retry after a timeout created a second order. The mobile offline outbox is built entirely on that key making replays safe, so its guarantee was fictional — including the reassurance in `outbox-store.ts` that a re-post is harmless if the first attempt did reach the server.

Worth noting how it hid: nothing failed. `PosReceiptNumberingIntegrationTest` passes a key and asserts `assertFalse(result.idempotencyHit())` on a first insert, which is the correct expectation and stays green whether or not the key is honoured. A dropped field in a mapper does not throw — it just quietly stops working, which is the argument for the field-by-field mapping assertions this plan calls for.

### Second bug: `BillingEntitlementService` built JSONB by string concatenation

Fixed in this pass; regression tests in `BillingEntitlementServiceTest`.

`metadata_json` is a `JSONB NOT NULL` column (`V24__billing_core_foundation.sql:175`). `recordActivated` built its payload as `"{\"externalOrderId\":\"" + externalOrderId + "\"}"` — with `externalOrderId` arriving from the payment provider. A single quote or backslash in that value produces malformed JSON, which Postgres rejects rather than stores.

The failure mode is what makes it matter: the customer has paid, the provider has confirmed, and the *entitlement activation* is what throws. Money taken, subscription not activated.

All five methods now serialize through Jackson, which removes the class of bug rather than escaping one field.

---

## 1. Snapshot

| | Count |
|---|---|
| `*Service.java` in main | ~230 |
| `*ServiceTest.java` in test | ~95 |
| `*Controller.java` in main | 72 |
| Controllers with any dedicated test | ~18 (several narrow) |
| Total test files | 350 `.java` files under `src/test/java` (278 when this plan was written) |

Roughly **135 services and 54 controllers have no dedicated test.** The existing 278 files are not thin work — POS offline sync, finance posting adapters, open items, billing settlement, pricing and AI knowledge are all genuinely well covered. The gaps are concentrated elsewhere, and they are not random.

---

## 2. The gap, by risk

Prioritised by what a defect costs, not by what is quickest to write.

### Architectural note: `@EndpointOwnership` declares capabilities, it does not enforce them

Found while covering `PlatformAdminInstaPayController`. Twenty-nine controllers carry `@EndpointOwnership(capability = "…")`, and nothing reads that annotation at runtime — there is no aspect or interceptor. `EndpointInventoryContractTest` checks it for presence and consistency, which is a documentation contract, not a security control.

Real enforcement lives inside the service methods (`requirePlatformCapability`, `assertAuthenticatedCapability`). For the InstaPay endpoints the two agree — both read endpoints enforce `platform.billing.read`, the decision endpoint enforces `platform.admin.write`, matching their annotations exactly. That was verified, not assumed.

Two consequences for this plan:

- **Controller tests should not assert capabilities** where the guard is in the service. Doing so duplicates coverage and, worse, implies the controller is where the check lives. What a controller *can* get wrong is losing the caller's identity — and if it did, the service would authorize the wrong principal rather than fail. That is what the controller tests pin instead.
- **A service method that forgets its check is invisible.** The annotation still advertises a capability, the contract test still passes, and the endpoint is open. Worth considering an aspect that enforces `@EndpointOwnership` directly, or a reflective test that walks each annotated handler and asserts the service it calls enforces the same capability. Neither exists today.

### Finding: `company.insights.ai` is a granted capability that nothing enforces

Surfaced while covering `CompanyInsightSecurityService`. The capability is:

- seeded in `V129__company_insight_capabilities_seed.sql` and granted to the `Owner` role;
- declared as a public constant, `CompanyInsightSecurityService.AI`;
- **never checked anywhere** — there is no `authorizeAi` method and no other reference in the codebase.

The AI narrative feature it appears to describe does exist, but runs inside insight *generation* (`CompanyInsightEngineService`), gated by `thresholds.aiEnrichmentEnabled()`, a global kill switch and a per-run budget. That path is a batch process with no user principal in scope, so a per-user capability check would not apply there — the current gating is reasonable for what it is.

So this is not an open door; it is a capability reserved for a user-triggered action that has not been built. Worth resolving deliberately rather than leaving ambiguous, because:

- Owners are granted a permission that does nothing, which makes the permission model misleading to anyone reading it;
- the constant sitting beside `VIEW`, `CONFIGURE` and `ADMIN` implies an `authorizeAi` that does not exist, so a future user-triggered narrative endpoint could easily be added on the assumption it is already wired.

No code was changed — whether to add the enforcement point or remove the capability is a product decision.

### Finding: the "branch belongs to tenant" guard is duplicated per call site

The same check — load the branch, compare its owning company to the requested tenant, reject on mismatch — appears independently in at least:

- `PlatformAdminFinanceService.ensureBranchBelongsToTenant` → `BRANCH_SCOPE_INVALID`
- `PlatformSupportService.createNoteForAuthenticatedUser` (inline) → `SUPPORT_NOTE_BRANCH_SCOPE_INVALID`
- `PlatformAdminBranchSettingsService.requireBranchScope` → `BRANCH_SCOPE_INVALID`, via a dedicated `dbBranchSettings.branchBelongsToTenant(tenantId, branchId)` query

Three copies, two distinct error codes, and **two different mechanisms** — Finance and Support load the branch and compare its owning company, while BranchSettings asks the database directly. Both are correct; having both means a reviewer has to recognise two shapes as the same control.

**`PlatformAdminLifecycleService` shows the better pattern.** Its branch operations take `(authenticatedName, branchId, request)` — no tenant id at all. With only one identifier there is no pairing to mismatch, so the entire class of bug is designed out rather than guarded against. Where an endpoint genuinely needs both, the guard is unavoidable; where the tenant can be derived from the branch, not accepting it is stronger than checking it. Each is correct where it stands, but the pattern has two costs: a new cross-tenant endpoint can simply omit it and nothing will notice, and clients branching on the error code have to know which endpoint they called.

Worth extracting into a single guard — likely on `PlatformAuthorizationService`, alongside the capability check it always follows — so that the omission becomes hard rather than easy. Not done here: it touches several services and is a refactor rather than a test.

### Third bug: the WhatsApp fallback encryption key was 33 bytes and never worked

Found by running `WhatsAppTokenEncryptionServiceTest`, not by reading the code — the first two observations below were written from a reading and both understated the problem.

`init()` fell back to the literal `"fallback_dev_key_32_bytes_length!"` when `whatsapp.encryption-key` was unset or shorter than 32 characters. Despite the name, that string is **33 characters**, and AES accepts only 16, 24 or 32 bytes. Nothing failed at startup, because `SecretKeySpec` does not validate length — `Cipher.init` does. So an unconfigured deployment came up reporting healthy and then returned `ENCRYPTION_ERROR` / `DECRYPTION_ERROR` 500s from **every** WhatsApp token read and write, with a single properties `WARN` as the only clue.

The test profile is exactly such a deployment: `VLS_WHATSAPP_ENCRYPTION_KEY is not properly configured` appears in every run.

The fix (`WhatsAppTokenEncryptionService`):

- the fallback literal is now exactly 32 bytes;
- key derivation truncates on **bytes** rather than characters, via a single `aesKeyBytes` helper.

For an already-configured ASCII key this derives byte-for-byte the same secret as `substring(0, 32)`, so existing ciphertext still decrypts. No ciphertext can exist under the old fallback, since it never successfully initialised a cipher.

Two tests pin it: `theBuiltInFallbackKeyIsActuallyAValidAesKey` and `aNonAsciiKeyOfThirtyTwoCharactersStillYieldsAWorkingCipher`.

### Observation: the fallback key is still a literal in the source

Not a defect in the cipher — the AES-GCM usage is correct, including a fresh IV per call and authenticated decryption.

Now that the fallback actually works, the original concern applies for the first time: a deployment that misses the configuration encrypts customer access tokens under a key published in the repository, and nothing at runtime distinguishes that from a correctly configured instance. Worth considering whether a missing key should fail startup outside dev profiles instead — deliberately not changed here, because it would fail the test profile too and that is a decision about deployment, not about tests.

### Fourth bug: the POS client decides how many loyalty points it earns

Found while covering `LoyaltyService`. **Not fixed** — unlike the three bugs above, the fix is a product decision about whether the client-side number is authoritative, so the behaviour is pinned in tests and left for a call.

The chain is complete and reachable from any authenticated POS session:

1. `CreateOrderRequest.loyaltyPointsEarned` is a client-supplied `Integer`, validated by `@PositiveOrZero` only — no upper bound, and no cross-check against anything.
2. `OrderService.toOrder:473` maps it onto the order.
3. `LoyaltyService.recordOrderEarn` uses it as the points to credit:

```java
int requestedPoints = Math.max(0, order.getLoyaltyPointsEarned());
if (requestedPoints <= 0 && (!config.active() || netAmount.compareTo(config.minEligibleAmount()) < 0)) {
    return new LoyaltyRecordedEarn(0, order.getClientId(), 0, false);
}
int points = requestedPoints > 0 ? requestedPoints : calculateEarnPoints(config, netAmount);
```

Because both program gates sit behind `requestedPoints <= 0 &&`, a non-zero claim skips all of them. The consequences, each pinned by a test:

- **The configured earn rate is not applied.** With `earnAmount = 100` and `earnPoints = 1`, a 100 EGP sale should earn 1 point. A request claiming 5000 credits 5000.
- **A paused program still earns.** `config.active()` is never consulted on the claim path, so switching loyalty off for a branch does not stop points being credited there.
- **The minimum spend is not enforced.** A 10 EGP sale against a 1000 EGP minimum credits whatever it claims.

Points convert to order discounts through the reward table, so this is a monetary write with no server-side derivation behind it. `@PositiveOrZero` blocks only negatives, which the service clamps anyway.

**Threat model, stated honestly:** this needs an authenticated user who can already create orders, so it is insider or compromised-client abuse rather than an anonymous exploit — a cashier inflating a friend's balance, or a tampered offline client replaying inflated earns. That lowers the severity but not the exposure: the offline POS outbox posts orders assembled on the device, which is exactly where a client-authoritative number is least defensible.

**The shape of a fix** (not applied): treat the claim as advisory and recompute server-side — either ignore `loyaltyPointsEarned` entirely and always call `calculateEarnPoints`, or keep it only as a display hint and reject the order when it disagrees with the computed value. Moving the two gates out from behind `requestedPoints <= 0 &&` is the minimum change and would restore the paused and minimum-spend controls on its own. Any of these will change what the mobile client sees, which is why it is a decision rather than a patch. `LoyaltyServiceTest.clientSuppliedPointsAreWrittenVerbatimWithoutRecalculation` and its two siblings will fail deliberately when the behaviour is corrected.

### Finding: the postable-leaf invariant is enforced on the side that cannot violate it

Surfaced while covering `FinanceSetupService`. `validateAccountRequest` carries the rule:

```java
if (postable && dbFinanceSetup.accountHasChildren(companyId, excludedAccountId)) {
    throw ... "FINANCE_ACCOUNT_POSTABLE_WITH_CHILDREN" ...
}
```

`excludedAccountId` is the account being edited — and on the **create** path it is `null`, so the query asks whether a null account has children. A brand-new account has none, so the outcome is correct by accident and the check does nothing there.

The gap is on the other side of the relationship. Creating a child under an existing **postable** parent neither re-checks nor clears the parent's `postable` flag, and nothing else does either. So:

1. create account `1000`, postable, no parent — allowed, correctly;
2. create account `1100` with parent `1000` — allowed, and nothing looks at `1000`;
3. `1000` is now postable *and* has a child, which the rule above says is forbidden.

Nothing notices until somebody happens to edit `1000`. In the meantime `FinanceJournalService.validateManualJournalLine` accepts journal lines against it, because its only test is `account.isPostable()`. An amount posted to a postable parent is then counted both directly and again in any report that rolls up its children.

**The fix** (not applied) is to check the parent rather than the child: on create and on reparent, reject when the proposed parent is postable, or clear the parent's flag as part of the same transaction. Either changes behaviour for existing data that may already be in this state, which is why it is written up rather than patched. `thePostableLeafRuleIsVacuousWhenCreatingAnAccount` pins the current behaviour and explains the consequence.

### Observation: account codes have no format rule, and paths are built by joining them with dots

Also from `FinanceSetupService`. `accountCode` is validated only for null/blank — unlike mapping keys and tax codes, which each have a `Pattern`. But `resolveAccountHierarchy` builds the materialised path as `parent.getAccountPath() + "." + normalizedCode`, and `updateDescendantAccountPaths` rewrites subtrees by path prefix.

So an account code containing a dot — `1010.5` — produces a path indistinguishable from a real parent/child pair, while `accountLevel` still counts only one level. Path and level then disagree, and a subtree rewrite can match rows that are not actually descendants. Adding a pattern for account codes that excludes `.` would close it; the cycle check's use of `existing.getAccountPath() + "."` is already careful about the separator, which suggests the dot is meant to be structural.

### Observation: `finance.entry.create` guards two of five creates

Three separate findings in this plan now converge on the same capability. `FinanceSetupService` uses `finance.entry.create` for creating a fiscal year and a fiscal period, but `finance.entry.edit` for creating accounts, tax codes and account mappings. Adding the journal and projection findings above, `finance.entry.edit` currently authorises:

- editing, voiding and validating a draft journal;
- **posting a journal to the ledger** and **reversing a posted one**;
- **rebuilding the account balance projection** for a period;
- creating, modifying and deleting accounts, tax codes and account mappings.

`finance.entry.create` authorises creating a fiscal year or period, and nothing else. The split does not track any obvious line — not read/write, not routine/privileged, not setup/transaction. Worth reviewing as one piece rather than three, since the useful separations (post, reverse, rebuild, and chart-of-accounts changes) are all currently on the same side of it.

### Observation: the two delete failure paths share a code but not a status

`deleteWithIntegrityHandling` maps a zero row count to **409** and a `DataIntegrityViolationException` to **400**, both carrying the same error code (`FINANCE_ACCOUNT_DELETE_BLOCKED` and friends). A client branching on the code cannot tell "still referenced" from "already gone"; one branching on status sees the same code under two statuses.

Separately, `deleteAccountMapping` is the only one of the five deletes that does not route through that helper: it inlines the row-count check, uses `FINANCE_ACCOUNT_MAPPING_DELETE_FAILED` rather than the `*_DELETE_BLOCKED` name its siblings share, and has no `DataIntegrityViolationException` handling at all — so a foreign-key refusal there surfaces as a 500 rather than a 400.

### Finding: a payroll run stops being reversible the moment the first payment lands

Surfaced while covering `PayrollStateMachineService`. The transition table allows:

```java
"POSTED",         Set.of("PARTIALLY_PAID", "PAID", "REVERSED"),
"PARTIALLY_PAID", Set.of("PAID"),
"PAID",           Set.of(),
```

`REVERSED` is reachable from `POSTED` and nowhere else. So a run found to be wrong after the first payslip has been paid has no reversal path at all — not from `PARTIALLY_PAID`, not from `PAID`. `CANCELLED` is likewise unavailable from `APPROVED` onwards, which is correct (cancelling a posted run would erase rather than reverse it), but it means a partly-paid incorrect payroll has no modelled exit in either direction.

This may well be deliberate: reversing a partly-disbursed payroll means clawing back money that has already left, and forcing that through a manual finance journal rather than a state transition is a defensible choice. The problem is that it is currently a *consequence of a table* rather than a stated rule — nothing in the code or docs says "a paid run is final", and the next person to need the transition is likely to add the edge without realising why it was absent.

Two things worth deciding: whether `PARTIALLY_PAID → REVERSED` should exist (with whatever clawback handling that implies), and if not, whether the refusal deserves its own error code rather than the generic `PAYROLL_INVALID_STATUS_TRANSITION`, so the UI can explain *why* instead of just refusing. Pinned as-is in `aRunStopsBeingReversibleOnceAnyPaymentHasLanded`, which names the intent so the next reader is not guessing.

### Observation: three of four billing payment endpoints carry no `@EndpointOwnership`

While covering `BillingInvoicePaymentController`: only `settleFromBalance` declares the annotation. `previewPayment`, `initiatePayment` and `latestPaymentAttempt` enforce capabilities identically in code but declare nothing, so the endpoint inventory under-reports this controller by three. Since `EndpointInventoryContractTest` checks the annotation for presence and consistency where it exists rather than requiring it everywhere, the gap passes. Cheap to close, and worth closing while the capability strings are fresh.

### Observation: `estimate` writes, and does so outside a transaction

`LoyaltyService.estimate` calls `loyaltyRepository.getOrCreateAccount`, which inserts a loyalty account row. So quoting a customer's points on the POS screen creates persistent state, and `estimate` carries no `@Transactional`, so that insert commits independently of whatever the cashier does next. Abandoned sales therefore leave loyalty accounts behind for customers who never earned anything.

Harmless in itself — the row is empty and would be created on the first real earn anyway — but it makes "number of loyalty accounts" a count of customers *looked at* rather than customers *enrolled*, which is the sort of thing that quietly misleads a report later. `listRewards` has the same shape.

### Observation: return reversal is the one loyalty path with no error translation

`reserveRedemption`, `releaseRedemption` and `confirmOrderRedemption` each catch `IllegalStateException` and rethrow a coded `ApiException` — `LOYALTY_REDEMPTION_NOT_AVAILABLE` (409), `LOYALTY_REDEMPTION_NOT_FOUND` (404) and `LOYALTY_REDEMPTION_CONFIRM_FAILED` (409) respectively. `reverseOrderDetailReturn` has no catch, so the same class of failure escapes raw and `GlobalExceptionHandler` renders it as a 500 with no loyalty code. Three siblings agree and the fourth does not; the odd one out is on the returns path, where a failure means points were not clawed back.

Also worth noting while nearby: `TenantSqlIdentifiers.requirePositive` throws `IllegalArgumentException`, which the global handler maps to a 400 `INVALID_REQUEST`. Correct status, but a generic code — every other Tier 1 service in this plan raises a specific one, so clients cannot distinguish a bad branch id here from any other malformed request.

### Finding: posting a journal to the ledger needs only `finance.entry.edit`

Surfaced while covering `FinanceJournalService`. The manual journal has four capabilities' worth of distinct authority and three capability strings:

- `finance.entry.read` — list, detail, lines
- `finance.entry.create` — create a draft
- `finance.entry.edit` — update a draft, **void** it, **validate** it, **post it to the ledger**, and **reverse a posted journal**

There is no `finance.entry.post`. The draft → validated → posted state machine reads like a maker-checker workflow — that is what a separate `validated` state is normally *for* — but no capability separates the maker from the checker. Whoever may fix a typo in a draft may also validate it, post it, and reverse someone else's posted entry.

This is the same shape as the `DynamicPricingSecurityService` finding above, where `submit`/`approve`/`apply` collapse onto one capability string and let a submitter approve their own price change. Here the collapse spans a ledger boundary, so the cost is higher.

No code changed — adding `finance.entry.post` (and possibly `finance.entry.reverse`) means a capability seed migration and a decision about which existing roles inherit it, which is a product call. `FinanceJournalServiceTest.postingIsGatedOnEditRatherThanADedicatedPostingCapability` pins the current behaviour and says why it is recorded rather than endorsed, so the test will fail deliberately if someone adds the separation without updating the plan.

### Observation: company existence is disclosed before the capability check

Every entry point calls `requireCompany(companyId)` before `authorizeRead`/`authorizeCreate`/`authorizeEdit`. So a caller with no capability on company 7 receives 404 `FINANCE_COMPANY_NOT_FOUND` for a company id that does not exist and 403 for one that does — a cross-tenant existence oracle, cheap to enumerate over a small integer id space.

Low severity on its own: company ids are not secret, and the same ordering appears elsewhere in the codebase. Worth fixing as a pattern rather than a bug, and worth noting that authorizing first would also save a query on the denied path. Pinned as-is in `aMissingCompanyIsReportedBeforeTheCapabilityCheckRuns`.

### Observation: `FINANCE_VERSION_CONFLICT` covers six different failures

`postValidatedManualJournal`'s `UPDATE` carries seven predicates — company, journal id, `status = 'validated'`, `source_module = 'manual'`, `total_debit = total_credit`, `total_debit > 0`, `version = :version` — and the service maps a row count of zero to `FINANCE_VERSION_CONFLICT` regardless of which one failed. The redundancy is good defence in depth: the balance rule is enforced independently in SQL as well as in `validatePersistedDraftLines`, so a service-layer mistake cannot post an unbalanced journal. The diagnostics are the cost — an operator seeing "version conflict" cannot tell a genuine lost race from a journal that is unbalanced at the row level.

Not worth splitting the SQL, but a `SELECT` on the failure path to classify the cause before throwing would turn an unexplained 409 into an actionable one. `markOriginalJournalReversed` has the same shape.

One thing that is correct and easy to break: `allocateManualJournalNumber` runs *before* the version check, so a lost race burns a number. It stays gap-free only because the sequence lives in a `finance_journal_sequence` row read `FOR UPDATE` rather than in a Postgres `SEQUENCE`, so `@Transactional` rolls the increment back. Migrating that table to a real sequence for concurrency reasons would silently introduce permanent gaps in an audit-visible numbering.

### Tier 1 — money, auth, and cross-tenant surfaces

These move money, decide access, or cross tenant boundaries. A silent defect here is not a bug report, it is a reconciliation problem discovered weeks later.

| Class | Why it ranks here |
|---|---|
| ~~`AuthenticateController`~~ | **Done.** Correction: not "no test at all" — `LoginRateLimitIntegrationTest` already covered the throttle (401s then 429 `LOGIN_RATE_LIMITED`). `AuthenticateControllerTest` adds token issuance, the principal `" : "` split, counter reset on success, validation, and X-Forwarded-For resolution. |
| ~~`OrderController`~~ | **Done.** `OrderControllerV2Test`: 200-vs-201 replay distinction, capability and tenant-scope enforcement and their ordering, resolved-vs-path company id, shift-conflict propagation. |
| ~~`OrderService`~~ | **Done.** `OrderServiceTest` pins every field `toOrder` maps. This is what surfaced the dropped idempotency key (§0b). |
| ~~`PosSalePostingService`~~ | **Done.** `PosSalePostingServiceTest` covers the money rules: partial-payment rejection, credit-sale client/supplier requirements, positive-balance requirement, credit-control denial and that it checks the *remaining* balance, receivable posting split (open item at full total, deposit as a separate receipt), and cash-drawer amounts per payment type. Shift validation remains in `PosSalePostingServiceShiftValidationTest`. |
| ~~`LoyaltyService`~~ | **Done.** `LoyaltyServiceTest` (37 cases): the earn calculation (unit flooring, the zero-earn-amount division guard, net-vs-gross, the expiry window), that every `recordOrderEarn` guard path returns a record rather than null — the contract `PosSalePostingService` depends on and the one that caused ten NPEs in the first run — the three redemption error-code translations, and the return-reversal clamps. **Found a live trust-boundary defect: the client's claimed points are written verbatim.** See below. |
| ~~`BillingAccountService`~~ | **Done.** `BillingAccountServiceTest`: lookup-before-create idempotency, tenant/company id duplication, and currency normalization — including the `"le"` legacy alias, which the SQL's case-insensitive comparison cannot rescue and whose loss would split a company's ledger across two accounts. |
| ~~`BillingEntitlementService`~~ | **Done.** `BillingEntitlementServiceTest`: the four lifecycle transitions and JSON-valid metadata. Surfaced the JSONB concatenation bug (§0c). |
| ~~`BranchSubscriptionService`~~ | **Done.** `BranchSubscriptionServiceTest`: activation on provider payment, the shared `"active"` vocabulary, JSONB validity, and that an unmatched order id silently updates nothing. |
| ~~`BillingProviderEventService`~~ | **Done.** `BillingProviderEventServiceTest`: processed/failed recording and the replay guard, including that an unknown event returns false rather than throwing — the literal-first `equalsIgnoreCase` is what makes that safe and is trivially "cleaned up" into an NPE on every first delivery. |
| ~~`BillingFawryPayWebhookController`~~ | **Done.** `BillingFawryPayWebhookControllerTest`: GET/POST forwarding, null-body tolerance, and the merge precedence where query parameters override body fields. |
| ~~`CompanySubscriptionTopUpController`~~ | **Done.** `CompanySubscriptionTopUpControllerTest`: 200-vs-201 replay status, actor attribution, optional-field tolerance, and a full positional check of all ten service arguments. Capability enforcement lives in `BillingInstaPayReceiptService` (already tested), so it is not duplicated here. |
| ~~`CompanySubscriptionOperationsController`~~ | **Done.** `CompanySubscriptionOperationsControllerTest`: full positional verification of all four endpoints. `ledger` and `payments` share an eleven-parameter shape where `direction`/`transactionType` and `status`/`kind` occupy the same `String` positions, so a copy-paste between handlers filters by the wrong column without a type error. |
| ~~`BillingInvoicePaymentController`~~ | **Done.** `BillingInvoicePaymentControllerTest` (21 cases). This is the counter-example to the `@EndpointOwnership` note below: authorization really does live in this controller, in a private `assertCapability`, so the tests assert capabilities here rather than deferring. Covers read-vs-write capability separation across the four endpoints, the rollout kill switch firing before the invoice is looked up at all, tenant scope taken from the invoice rather than the caller, the 201/200/204 distinctions, that `settleFromBalance` deliberately skips the checkout hydrator, and — the reason this controller is not merely thin — actor attribution against a two-argument overload that hardcodes `"System"`. |
| ~~`BillingCompanyBalanceController`~~ | **Done.** `BillingCompanyBalanceControllerTest`: read-vs-write capability separation (a write endpoint silently downgraded to the read capability would let anyone who can view balances mint credit), authorization before every service call, and that credit and reversal dispatch to distinct methods despite sharing a request type and a 201. |
| ~~`PlatformAdminInstaPayController`~~ | **Done.** `PlatformAdminInstaPayControllerTest`: delegation of caller identity, filters and decision body across the three endpoints. Capability enforcement lives in the service (already tested) — see the `@EndpointOwnership` note below. |
| ~~`FinanceJournalService`~~ | **Done.** `FinanceJournalServiceTest` (48 cases): the whole manual lifecycle — draft → validated → posted → reversed — with every guard code pinned. The load-bearing cases are the four optimistic-lock boundaries, which assert not just `FINANCE_VERSION_CONFLICT` but that a lost race leaves account balances untouched and writes no audit event; and `FINANCE_JOURNAL_TOTAL_MISMATCH`, where the header claims 600/600 while the persisted rows say 500/500. Also: drafts never draw from the `MJ-` sequence, period boundary dates are inclusive, a soft-locked period still accepts journals, `postable` and `status = active` are both required on an account, and the reversal's two independent already-reversed guards. Surfaced three observations below — no code changed. |
| ~~`FinanceSetupService`~~ | **Done.** `FinanceSetupServiceTest` (46 cases) over the chart of accounts, fiscal years and periods, tax codes and account mappings. Weighted towards the parts with real logic: the account hierarchy (path built by dot-joining codes, level derived from the parent, the descendant rewrite after a move, and the cycle check that stops an account being reparented under its own descendant), the nine interacting tax-code rules and their `active &&` gating, and mapping scope. Surfaced three inconsistencies, all pinned as-is — see below. |
| ~~`FinanceProjectionService`~~ | **Done.** `FinanceProjectionServiceTest` (17 cases): reset-before-recompute ordering (reversing it would erase the rebuild), the four adjacent row counts asserted positionally, the `compareTo`-not-`equals` balance verdict, and the audit written after the work rather than before. |
| ~~`PayrollStateMachineService`~~ | **Done.** `PayrollStateMachineServiceTest` (20 cases). The graph is pinned twice — edge by edge, and exhaustively over all 100 status pairs asserting that the 88 outside the table are refused, so an accidentally widened entry fails rather than passes quietly. Also the fail-closed `getOrDefault` default, case sensitivity, null handling, and that the editable set is exactly the two pre-approval statuses. Surfaced the reversal gap below. |
| ~~`WhatsAppTokenEncryptionService`~~ | **Done.** `WhatsAppTokenEncryptionServiceTest`: round-trip, per-call random IV, GCM tamper detection on both ciphertext and IV, null passthrough, and that the configured key actually reaches the cipher. **Found a production bug** — the fallback key was 33 bytes and had never worked; see below. |
| ~~`AiPermissionService`~~ | **Done.** `AiPermissionServiceTest` (28 cases): HELP bypass, the tools kill-switch applying to admin too, admin via role *or* capability (exact set match, case-insensitive), per-mode capability sets not leaking across modes, conversation isolation by both company *and* user, branch revalidation on access, deny-by-default for unmapped tools, and secret masking. |
| ~~`DynamicPricingSecurityService`~~ | **Done.** `DynamicPricingSecurityServiceTest`: every capability string pinned exactly. Ten near-identical one-line methods make a copy-paste slip invisible — and the sharpest case is `submit`/`approve`/`apply` collapsing onto one string, which would let whoever submits a price change approve their own. Also covers the two-capability USD cost edit and its short-circuit, `canReadCost` staying a soft boolean, and `requirePolicyManage` accepting a null branch. |
| ~~`CustomerBehaviorSecurityService`~~ | **Done.** `CustomerBehaviorSecurityServiceTest` (18 cases): view demands the feature capability *plus* `clients.account.read` and `pos.sale.read`, because the analytics are derived from both — dropping either would expose an aggregate of data the caller cannot open directly. Also AI layering on top of view, per-branch validation of every requested branch, normalization defaults/dedup/rejections, and company-wide config write. |
| ~~`CompanyInsightSecurityService`~~ | **Done.** `CompanyInsightSecurityServiceTest`: three distinct capabilities, company taken from the resolved context (no method accepts a company id), company-scoped null-branch checks, resolution-before-authorization ordering. Surfaced the unenforced `company.insights.ai` capability — see below. |
| `PlatformAdmin*Service` (8 classes) | Cross-tenant admin surface. **`Lifecycle` done** (`PlatformAdminLifecycleServiceTest`): company vs branch lifecycle gated by separate capabilities, archived tenants immutable, and a no-op suspend still audited as `rejected` so "nobody tried" stays distinguishable from "someone tried and nothing moved". **`Finance` done** (`PlatformAdminFinanceServiceTest`): the cross-tenant guard — pairing one tenant's id with another tenant's branch is rejected as `BRANCH_SCOPE_INVALID`, asserted on all three read methods because the check is copy-pasted into each rather than sitting in one entry point. Plus capability enforcement and page/size clamping. **`Support` done** (`PlatformSupportServiceTest`): read/write capability separation, the branch-scope guard, and allow-list validation of note type and visibility with case normalization. **`BranchSettings` done** (`PlatformAdminBranchSettingsServiceTest`): read/write capability separation on configuration, branch-scope guard on both scoped methods with the rejection landing before the write, and global definitions correctly not branch-scoped. **`ConfigurationInspector` done** (`PlatformAdminConfigurationInspectorServiceTest`): only `getConfigurationPortalForAuthenticatedUser` checks the capability; the other four methods are projections that route through it. The tests pin that routing, because "optimising" any projection to query its own repository directly would read as a simplification and would drop the only authorization check on that path. **`Plan` done** (`PlatformAdminPlanServiceTest`): `getPublicActivePlans` is deliberately unauthenticated and passes `activeOnly = true`; the authenticated listing passes `false` and sees drafts and retired plans. The two differ by one boolean, and flipping it would publish unreleased pricing to the marketing site without failing, logging, or looking wrong. **`Metrics` done** (`PlatformAdminMetricsServiceTest`): three surfaces on three distinct capabilities — revenue under `platform.billing.read` rather than the generic admin read, so seeing which tenants exist does not imply seeing what they pay. Also pins that `refreshDailyMetricsForSystemSchedule` performs no capability check, which is correct: it runs under `@Scheduled` with no principal, and the naming (`ForSystemSchedule` vs `ForAuthenticatedUser`) carries the distinction. **`Overview` done** (`PlatformAdminOverviewServiceTest`): a missing metrics snapshot yields zeroes rather than nulls while leaving the *date* null, so "the aggregation has not run" stays distinguishable from "a quiet day". Both near-duplicate branches are asserted to populate status, alerts and recent actions — the null branch returns early and is the one that gets forgotten. **All eight `PlatformAdmin*` services now covered.** |

### 0g. Sixth bug: a null branch in a capability check means "the caller's own branch", not "company-wide"

**Not fixed — the mechanism is a two-line fallback, but every call site has to be reviewed before it changes.** This is the most consequential thing found in the Tier 2 pass, and it was reached by following a question the `FixAreaService` coverage raised rather than by reading the authorization code directly.

`AuthenticatedEffectiveConfigurationService.resolveTenantContext` (lines 128–131):

```java
Integer activeBranchId = requestedBranchId;
if (activeBranchId == null && user.getBranchId() > 0) {
    activeBranchId = user.getBranchId();
}
```

So `assertAuthenticatedCapability(name, companyId, null, capability)` does **not** ask "does this user hold the capability company-wide". It resolves the caller's capabilities **in the context of the caller's own branch** and checks there. A branch-scoped grant satisfies it.

That is a reasonable default for a *read* that is genuinely company-wide, and it is what makes `searchFixSlots` work. It is dangerous wherever the statement underneath is not branch-scoped, because the null then means "authorize against my branch, act on any".

**Confirmed instance.** The three fix-area lifecycle writes pass a null branch *and* their SQL matches on `faId` / `order_id` alone within the company schema. A user holding `pos.repair.edit` in branch 3 can therefore, on branch 5's repair ticket:

- `markSlotPaidAndSave` — mark it paid and flip its parts to deducted, moving stock;
- `reverseRepairPayment` — restore it to active and un-deduct those parts;
- `closeSlot` — **`DELETE FROM …fix_area_parts WHERE fa_id = ?`**, then hide the ticket.

The last is destructive and unrecoverable. All three need only the ticket's id, which is a small integer.

**Second confirmed instance: archiving a client.** `ClientController.setClientStatus` passes a null branch for `clients.account.archive`, and `DbClient.updateClientStatus` ends `WHERE c_id = ?` — no branch predicate. So a user can archive or restore any client in the company, including another branch's.

This one is the clearer evidence that the pattern is an oversight rather than a design choice, because the contrast sits ten lines below it in the same file. The **read** path, `getClientByPhoneNumberOrName(..., List<Integer> branchIds, ...)`, takes an explicit list of readable branches built by `ClientController.resolveReadableBranchIds`. Clients are demonstrably branch-scoped data, carefully filtered on read — and the archive write drops the filter entirely.

**Scope.** This is intra-company: `resolveTenantContext` still enforces tenant membership and throws `TENANT_ACCESS_DENIED`, so it is not cross-tenant. The exposure is one branch's staff acting on another branch's records inside the same company — which matters for exactly the multi-branch tenants this product is sold to.

### The deciding question is the capability's declared scope, and it splits the cases

Two earlier drafts of this section got the classification wrong in both directions. The capability seed migrations settle it, and they supply the rule that should have been applied from the start:

> **A null branch is safe if and only if the capability's `platform_capabilities.scope_type` is `'company'`.**

If a capability is declared `'branch'`, roles can hold it at branch scope, and the null-branch fallback then resolves to *the caller's own branch* — passing a check the caller would fail for the branch they are actually acting on.

| Capability | Declared `scope_type` | Verdict |
|---|---|---|
| `pos.repair.edit` | **`branch`** — and `Cashier` and `BranchManager` are granted it at `'branch'` scope in `V17` | **Exploitable in a default install** |
| `clients.account.archive` | `company` (`V134`) | Consistent — not a bypass |
| all 18 `payroll.*` | `company` (`V72`) | Consistent — not a bypass |

**So the confirmed finding is one, not three, and it is worse than "theoretical".** `pos.repair.edit` is a branch-scoped capability granted by default to the `Cashier` role. A cashier in branch 3 holds it for branch 3; the null-branch check resolves to branch 3 and passes; and `closeSlot` then runs `DELETE FROM …fix_area_parts WHERE fa_id = ?` against branch 5's repair ticket. No unusual configuration is required — this is the shipped role seeding.

**I was wrong to call the client archive vulnerable.** `clients.account.archive` is declared company-scoped, so archiving any client in the company is exactly what the capability grants. What remains is a smaller inconsistency: the client *read* path filters by branch (`resolveReadableBranchIds` feeding a `branchIds` list) even though `clients.account.read` is also declared `'company'`. The read is stricter than the capability requires while the write is not — worth reconciling one way or the other, but it is a design question, not a hole.

**Payroll is likewise consistent**, which answers the question the previous draft left open. All eighteen capabilities are `scope_type = 'company'` and the role grants inherit that scope, so a branch-scoped payroll grant cannot exist and the uniform null-branch authorization is correct. Worth noting in passing: `BranchManager` receives the read-only payroll capabilities and `clients.account.read` at **company** scope, so a branch manager can see every branch's salaries and clients. That is explicit in the migrations and therefore a deliberate product decision rather than an accident — but it is the kind of decision worth having been deliberate about.

**This gives the systemic fix a concrete, mechanical form — now written.** The invariant is checkable rather than reasoned case by case: every `assertAuthenticatedCapability(..., null, capability)` call site must name a capability whose `scope_type` is `'company'`.

`NullBranchCapabilityScopeContractTest` does exactly that. It reads the sources directly (the idiom `RuntimeDdlRetirementTest` already uses), extracts every literal null-branch check, parses the declared scopes out of the `platform_capabilities` seed migrations, and fails on any branch-scoped capability authorized with a null branch. It would have caught the fix-area bug the day it was written.

Three details of how it is built, because each one is the difference between a guard and a comfort:

- **It ratchets rather than blocks.** `pos.repair.edit` is listed in `ACCEPTED_VIOLATIONS` so the build stays green while the fix is scheduled. A companion test fails if a listed capability *stops* appearing — so the entry cannot outlive the bug and quietly become a permanent exemption.
- **It refuses to pass vacuously.** Separate tests assert that the seed parse yields many rows with known scopes, and that the source scan matches at least one call site. A regex that silently stops matching is the most likely way for a test like this to rot into a no-op.
- **It states what it cannot see.** Calls routed through a local helper that forwards the null (`PayrollController.authorize`, `InventoryWorkspaceController.authorize`), branches computed as ternaries (`bid > 0 ? bid : null`), and capabilities passed as variables are all invisible to it. Those are worth closing, but the literal form is the common one and is what the confirmed bug looked like.

**The finance and billing null-branch sites have since been checked, and they are clean.** `finance.entry.read/create/edit` (V7, V13) and `company.settings.read/edit` (V7) are all declared `scope_type = 'company'`, granted to Owner and Accountant at company scope. So `FinanceSetupService`, `FinanceProjectionService`, `FinancePeriodCloseService` and `CompanySubscriptionOperationsService` all pass nulls for capabilities where a null is correct. `pos.repair.edit` remains the only confirmed violation.

**One refinement to the invariant, found while checking.** `platform_capabilities.scope_type` and `role_grants.scope_type` are separate columns and they can disagree. `V18__configuration_management_portal_branch_manager_grants.sql` grants `BranchManager` the company-declared `company.settings.read` at **`'branch'`** scope:

```sql
('BranchManager', 'company.settings.read', 'branch', 'allow', 'v1'),
```

So "the capability is declared company-scoped" does not guarantee every *grant* of it is company-wide. The contract test's rule is therefore a first approximation — a good one, because it catches the case that actually bit (a branch-declared capability), but it would not catch a company-declared capability granted at branch scope and then checked with a null branch.

In this specific instance nothing is exposed: the only null-branch consumer of `company.settings.read` is `AdminPublicCatalogController`, the data is company-wide storefront settings, a BranchManager reading it is the evident intent of a migration named "management portal branch manager grants", and `company.settings.edit` is not granted to that role at all. But the gap in the rule is real, and closing it means the test should eventually join on `role_grants` as well as `platform_capabilities` — flagging any capability that is checked with a null branch and granted anywhere at branch scope. That is a strictly better invariant and the same shape of query.

### Audit of the null-branch call sites

Four inventory and client sites carrying the `(companyId, null, capability)` shape were checked. **Two are vulnerable, two are not — and the two clean ones are clean by two different mechanisms that already exist in this codebase.**

| Site | Verdict | Why |
|---|---|---|
| Fix-area `markSlotPaidAndSave` / `reverseRepairPayment` / `closeSlot` | **Vulnerable** | No service-level re-check, and the statements match on `faId` / `order_id` alone |
| `ClientController.setClientStatus` | **Vulnerable** | No service-level branch check, and `updateClientStatus` ends `WHERE c_id = ?` |
| `InventoryWorkspaceController` | Safe | Its `authorize(...)` runs `tenantScopeGuard.requireScope(...)` first and then passes `scope.companyId()` / `scope.branchId()` — the check uses the *resolved* scope, never the raw null |
| `InventoryDraftApprovalController.updatePolicy` | Safe | The controller's null-branch check is redundant: `InventoryDraftService.updatePolicy` re-asserts `inventory.draft.policy.manage` against the real `branchId` before touching anything |
| `PayrollController` (whole controller) | **Different case — see below** | Uniformly company-scoped, which reads as intent rather than omission |

**Payroll is a separate case, and an earlier draft of this section overstated it.** `deactivateSalaryProfile` does have the shape — null branch, and `DbPayroll.deactivateSalaryProfile` ends `WHERE company_id = ? AND id = ?`. But reading the whole controller changes the reading: **nearly every id-addressed payroll endpoint does the same thing.** `approveRun`, `postRunToFinance`, `payAll`, `payEmployee`, `reverseRun`, `recalculateRun`, `cancelRun`, the three adjustment decisions, and every payment or payslip read all pass a null branch, and `PayrollRunService.get(companyId, runId)` resolves the run without a branch either.

Only `generateRun`, `ensureCurrentRuns` and the run list take a branch — the places where a branch is genuinely an input rather than a scope.

Uniformity like that reads as a design decision: payroll as a central finance function, where one administrator handles every branch. That is a normal way to build payroll, and it is materially different from fix-area, clients and the loose salary-profile read, where the **same file mixes both patterns** and the entity is demonstrably branch-scoped in its own read path. Those look like slips; this looks like a choice.

So the payroll exposure is conditional rather than confirmed: **if any `payroll.*` capability is ever granted at branch scope, the fallback silently promotes it to company-wide in effect** — a branch payroll clerk could then approve, post and pay another branch's run. Whether that can happen depends on how these capabilities are seeded and granted, which has not been checked. If payroll is only ever granted company-wide, the current code is consistent and safe; if it can be branch-scoped, this is the largest instance of the pattern in the codebase, because the operations disburse money.

**That question — can `payroll.*` be granted at branch scope? — is the one to answer**, and it is cheaper than auditing more call sites. It also decides whether the systemic `assertCompanyWideCapability(...)` change would need payroll to opt into it explicitly, which would be the honest way to record the intent either way.

`updatePolicy` is worth a closer look even though it is safe, because the controller passes `null` while a perfectly good `@RequestParam @Positive int branchId` sits in the same signature — and `authorizeChecker`, four lines below in the same file, passes its branch correctly three times over. The endpoint is protected only because the service happens to check again. That is defence in depth working as intended, but the controller half is still wrong and would become a live hole the moment someone "removed the duplicate check" from the service.

Not checked: the finance services and `CompanySubscriptionOperationsService`. That data is company-scoped by design, so a null branch there is likely deliberate rather than accidental.

**Two confirmed wrong, two safe, one a design question.** Every safe site got there a different way, and all three idioms are worth naming because the fix for the broken ones is to copy one of them:

1. **Resolve, then authorize** — `TenantScopeGuard.requireScope(...)` turns a null into a concrete scope and the capability check runs against that (`InventoryWorkspaceController`).
2. **Re-assert in the service with the real branch** — the controller check becomes advisory and the service enforces (`InventoryDraftService.updatePolicy`).
3. **Derive the branch from the entity** — `PayrollController.authoritativeBranch(...)` looks the branch up from the employee record and refuses if that user is not an active member of the company, then authorizes against the result. Strongest of the three: the caller never supplies a branch at all, so there is nothing to get wrong.

So the immediate work is small and not a design exercise. What makes it worth doing systemically is the proximity rather than the raw count: **two sites are confirmed wrong, one of the two safe ones is safe only because a duplicated check happens to exist, and payroll cannot be classified at all without knowing how its capabilities are granted.** That last point is the real argument. A bare `null` reads identically whether it means "genuinely company-wide", "I did not think about it", or "company-wide is the intended design here" — and the fallback resolves all three the same way. The pattern is not just error-prone; it makes deliberate decisions unreadable, which is why payroll took a full controller read to classify and still ends in a question.

An explicit `assertCompanyWideCapability(...)` for the deliberate cases, leaving a bare null as a compile error or a fail-closed check, turns every future occurrence into something a reviewer or a test catches. The three confirmed statements need their branch predicates either way.

Pinned by `FixAreaServiceTest.theThreeLifecycleWritesAreScopedToTheCompanyWithNoBranchAtAll`, which documents the mechanism at the call site.

### Correction: four of the Tier 2 "offline-sync services" are empty placeholders and should not be tested

The Tier 2 list below named seven uncovered offline-sync services. **Four of them contain no implementation at all**, and nothing injects them:

| Class | Its entire body |
|---|---|
| `PaymentCreationService` | `createPaymentsPlaceholder` — one `log.info("PLACEHOLDER: …")` |
| `InvoiceCreationService` | `createOfficialInvoicePlaceholder` — same shape |
| `InventoryMovementService` | `postInventoryMovementPlaceholder` — same shape |
| `FinancePostingService` | `postFinanceJournalPlaceholder` — same shape |

Each is `@Service`-annotated, so Spring instantiates it, but a search of `src/main/java` finds no reference to any of the four class names outside their own declarations. Writing tests for them would assert that a log statement logs — it would raise the coverage number while testing nothing, which is precisely the outcome §6 says this plan exists to avoid. **They are removed from the Tier 2 list.**

**The work they were scaffolded for is done elsewhere, and done well.** `OfflineOrderPostingProcessor` posts offline orders through `PosSalePostingService.postSale(...)` — the same service the online POS path uses, which is Tier 1 and covered by `PosSalePostingServiceTest`. Finance is enqueued through that path with explicit status tracking (`ENQUEUED` / `UNAVAILABLE` / `ENQUEUE_FAILED`), duplicate posting is blocked on import and idempotency metadata, and the whole thing runs inside a `TransactionTemplate`. One posting path shared between online and offline is the right design; the placeholders are scaffolding from an earlier one where offline would have had its own.

So this is dead code rather than a gap — but dead code that misleads twice over. It put four phantom items in this plan's own backlog, and a reader opening the offline package finds classes named `PaymentCreationService` and `FinancePostingService` that imply offline maintains a second posting pipeline, when the deliberate decision was not to. Deleting all four is the remedy; none has a caller to break.

### Observation: two validation services, and the emptier one's TODOs describe the other's work

Found on the first Tier 2 pass, covering `OfflineOrderValidationService`. There are two similarly-named validators on the offline path and they are very unevenly loaded:

- **`OfflineOrderValidationService`** (this one) runs at HTTP ingress from `PosOfflineSyncService`. It checks four things: batch non-empty, batch size, order identifiers present, item count. It then carries seven `TODO` comments — validate product exists, prices unchanged, tax correct, discount rules, **payment totals match order total**, stock availability, shift open.
- **`OfflineOrderImportValidationService`** runs later and asynchronously, from `OfflineOrderValidationProcessor`, against the stored import record. It does tenant/device/cashier ownership, the idempotency match, product resolution by id or barcode, branch availability, the lowest-price floor, per-line total arithmetic, header-total consistency, and payment consistency. It has a test.

So **five of the seven TODOs are already implemented** — just in the other class. Read literally, the list says the offline path accepts unpriced, unbalanced orders; it does not. That is the kind of comment that costs someone an afternoon, or worse, prompts a second implementation of a check that already exists.

Two further things fell out of tracing it:

- **`OfflineOrderValidationService.validateOrder(...)` is never called.** `PosOfflineSyncService` invokes `validateBatch` only, and no other call site exists in `src`. The per-order structural checks it performs are therefore dead — the equivalent checks on the live path are `validateRequiredString` inside the import validator. It is pinned by tests anyway, so that wiring it up later is a decision rather than a rediscovery.
- **Stock availability is genuinely unimplemented, and that is probably right.** No stock check exists in either validator. For offline sync it should not: the sale already happened in the shop, so rejecting the upload because stock now reads zero would discard a real transaction. Driving stock negative is the correct outcome. Worth replacing that TODO with a sentence saying so, before someone "fixes" it.

The cheap remedy for all of this is deleting the stale TODOs and leaving a pointer to `OfflineOrderImportValidationService`. Not done here — it is a comment change in a class this pass was only meant to cover.

### Tier 2 — core domain, high blast radius

**Started.**

- ~~`OfflineOrderValidationService`~~ — `OfflineOrderValidationServiceTest` (13 cases): the inclusive batch and item limits at their exact boundaries, both configurable rather than hardcoded, the distinct `BATCH_TOO_LARGE` versus `VALIDATION_FAILED` codes, and that a structurally valid order passes even with nonsense totals, because the arithmetic lives in the other validator. See the observation above.
- ~~`PosDeviceService`~~ — `PosDeviceServiceTest` (19 cases): registration idempotent on `deviceCode` (a reinstalled till must not get a second device row and a split sync history), all three `PosDeviceStatus` values plus not-found through the admission gate, status checked before the offline-permission flag, and the deliberate asymmetry that heartbeat does *not* gate on status while `validateDeviceForOfflineSync` does. Three gaps pinned as-is: the new-device response is built from literals, `registered_by` is always null, and the offline window is not enforced. See below.

- ~~`BootstrapDataService`~~ — `BootstrapDataServiceTest` (26 cases): the page-size clamp in both directions, cursor parsing, and the "already current" short-circuit including the part that matters most — that it does *not* fire mid-pagination, or a device would be cut off after page one of a large catalogue because its version already matches the one it is downloading. Also the backfill side effect, the five unpaginated data types, and the POS-settings assembly. Three findings below.

- ~~`InvoiceService`~~ — `InvoiceServiceTest` (22 cases): idempotency by `(source_type, source_id)`, which is the only thing standing between a renewal retry and a customer billed twice; the three adjacent `BigDecimal` parameters (`subtotalAmount`, `totalAmount`, `dueAmount`) asserted positionally with distinguishable values; the derived `paid`/`open` status; and the overpayment floor that stops a negative due amount reading as customer credit.

- ~~`SalesAnalyticsService`~~ — `SalesAnalyticsServiceTest` (16 cases): tenant guards, `INVALID_DATE` handling and parameter trimming, and the PDF row limit including the `Math.max(configured, 100)` floor, which is observable only through the effective limit quoted in the refusal message. **Two suspected problems were checked and are not problems**, both worth recording so the next reader does not re-investigate: the service takes no `AuthorizationService`, but `DVSalesCompanyController` asserts `finance.report.read` before delegating, so authorization is in the right place per the `@EndpointOwnership` note; and the unvalidated `hours` window reaches `DbDvCompany` as a bound `?::interval` parameter rather than by concatenation, so it is not an injection vector. What it *is* is unvalidated — a value Postgres cannot cast produces a driver error and a 500 where every other malformed input on this service returns a coded 400. **Deliberately not covered:** everything past the PDF row guard, including the private `escapeHtml` that is the only thing between a product name and the generated markup. Reaching it needs a real render; that path wants an integration test and the class doc says so rather than implying coverage.

- ~~`DamagedItemService`~~ — `DamagedItemServiceTest` (24 cases): the branch-mismatch and stock guards, the four writes and the combined check that rolls them all back, and both branches of the deferred finance posting — including the one that matters, driven through `TransactionSynchronizationManager` to prove the enqueue really does wait for the commit rather than firing inline. Found a defect (below).

- ~~`UserPerformanceService`~~ — `UserPerformanceServiceTest` (21 cases). Almost pure date arithmetic, none of it visible in the response except through two printed dates, so the tests capture the `LocalDateTime` bounds handed to the repository and assert on those. Three properties carry it: the half-open `[from, to)` window ending at tomorrow's midnight so today's trading counts, the printed `endDate` subtracting a day back to an inclusive label, and the comparison window derived by subtracting the current window's own duration — equal in length and adjacent without overlapping, which is what makes every percentage on the dashboard meaningful. **Two suspected problems checked and dismissed:** the `@Cacheable` key omits the date although every range is relative to `LocalDate.now()`, but the TTL is 60 seconds, so the worst case is a minute of yesterday's "TODAY" just after midnight; and the service applies no tenant guard because nothing reaches it from a caller — `UserController.getMyPerformance` derives the user name from the principal and the company and branch from that user's own row. Two real inconsistencies pinned below.

- ~~`InsightDirtyQueueService`~~ — `InsightDirtyQueueServiceTest` (12 cases). Mostly SQL, so the tests assert nothing about the statements; they cover the values the service computes before binding (default reason, debounce floor) and the one behavioural promise in its contract — `enqueue` is called from inventory write paths and must never break them, while the draining side deliberately does *not* swallow so the scheduled job can retry.

- ~~`FixAreaService`~~ — `FixAreaServiceTest` (22 cases): create/update field handling and trimming, the three-way parts distinction (null leaves them alone, empty clears, populated replaces), and the lifecycle writes. **Two suspected problems checked and dismissed:** `updateFixAreaSlot` builds a `SlotsFixArea` with zeros and nulls for five fields, but the UPDATE's SET clause never mentions those columns so nothing is wiped; and the branch it takes from the request body appears in that statement's WHERE, so it is a scope filter rather than a reassignment — a wrong branch matches nothing and surfaces as 404. Both are pinned with the reasoning, including that adding any of those five columns to the SET clause would silently start blanking real data.

**Finding: repair-ticket branch scope is dropped on the three lifecycle writes.** Every operation on a fix-area slot is branch-scoped except three, and those three are the ones that settle money or close a ticket:

| Operation | Branch passed to `assertAuthenticatedCapability` | Branch in the SQL `WHERE` |
|---|---|---|
| `getFixAreaSlots`, `getFixSlotById` | path `branchId` | yes |
| `createFixAreaSlot` | path `branchId`, cross-checked against the body | n/a (insert) |
| `updateFixAreaSlot` | body `branchId` | yes — same value, so they agree |
| `searchFixSlots` | `null` | company-wide, deliberately |
| **`markSlotPaidAndSave`** | **`null`** | **none — matches on `faId` alone** |
| **`reverseRepairPayment`** | **`null`** | **none — matches on `order_id` alone** |
| **`closeSlot`** | **`null`** | **none — matches on `faId` alone** |

**This is confirmed reachable — see §0g below.** A null branch does not demand a company-wide grant; it silently resolves to the caller's *own* branch, so the check passes on their own permissions while the statement matches on `faId` alone.

Two smaller inconsistencies in the same class: `markSlotPaidAndSave` fails on `rows != 1` while `reverseRepairPayment` and `closeSlot` only fail on `rows == 0`, so a statement touching two tickets is an error on one path and a reported success on the other two; and `reverseMarkPaid` takes `faIds.get(0)` when an order links to several tickets, reversing one and leaving the rest pointing at a reversed order.

- ~~`CompanyInsightSettingsService`~~ — `CompanyInsightSettingsServiceTest` (13 cases). The defaults path is the one that actually runs, because most companies never open the insight settings screen — so the tests pin the whole default threshold set as a group (a quiet edit to any of them changes what every unconfigured tenant is alerted about), the best-effort currency lookup and its three fallbacks, and that `orElseGet` is not evaluated when a stored row exists.

- ~~`CompanyInsightEngineService`~~ — `CompanyInsightEngineServiceTest` (17 cases): rule isolation (one throwing rule costs its own category, not the run), the correlation layer (per-category cap, priority ordering, cap floored at one, suppressed candidates persisted rather than dropped), and the AI gating. **One thing checked and clean:** `suppressed()` rewrites the role to `SUPPRESSED`, so capped insights are never narrated — the cap doubles as a spend control.

- ~~`CompanyKpiAggregationService`~~ — `CompanyKpiAggregationServiceTest` (17 cases): the branch fan-out and the ordering that makes it safe (company row rebuilt only after every branch row, snapshot rebuilt only after the KPI work), the trailing re-close window including its negative floor, and range inclusivity in both directions. Surfaced the transaction finding below.

- ~~`ClientTradeInController`~~ — `ClientTradeInControllerTest` (16 cases): capability separation (the client statement is gated apart from the trade-in views, so a full financial position is not reachable with the lighter permission), paging argument positions, the 200-vs-201 replay distinction, and the optional notification integration. All four capabilities are `scope_type = 'company'` (V134), so the null branch on the reads is correct under §0g; the payment endpoint passes the body's branch, which is stricter still.

- ~~`FinanceJournalController`~~ — `FinanceJournalControllerTest` (13 cases). A pure delegator, so the tests cover only what a delegator can lose — but on this one that is a live risk. `getJournals` forwards **eleven** parameters including three consecutive `String`s (`status`, `journalType`, `sourceModule`), two consecutive `LocalDate`s and two consecutive `Integer`s; a transposition inside any of those runs compiles and silently filters or pages by the wrong thing, so every argument is spelled out literally with values a swap cannot survive. Also pinned: the optimistic-lock `version` is forwarded as the caller supplied it rather than defaulted (substituting it would defeat `FINANCE_VERSION_CONFLICT`), and every endpoint forwards the full `"name : role"` principal, which the service splits for the actor but authorizes on whole.

- ~~`FinanceDailyCashClosingReportController`~~ — `FinanceDailyCashClosingReportControllerTest` (13 cases): the eight-filter request assembly, the PDF response shape, and two things specific to a streaming export — that **authorization runs before an admission lease is taken**, and that the report is *not* written while the handler runs.

**Observation: the remaining seven Finance controllers do not warrant unit tests.** `FinancePeriodCloseController`, `FinanceProjectionController`, `FinanceReconciliationController`, `FinanceReportingController`, `FinanceObligationsReportController`, `FinanceSetupController` and `FinancePostingRequestController` are pure delegators — no branching, no authorization, no status logic, typically two or three short-signature methods each. A unit test of one asserts `verify(service).method(a, b)`, which restates the implementation.

More to the point, **their only real behaviour is in annotations a unit test cannot see**: `@RequestParam(defaultValue = "EGP")`, `@RequestParam(defaultValue = "pre_close")`, `@Positive`, `@DateTimeFormat`, `@Valid`. Calling the handler directly bypasses Spring's binding entirely, so the defaults and the validation never run. A test that appeared to cover those endpoints would be covering nothing that ships.

`FinanceJournalController` earned its test because eleven parameters with three same-typed runs is a genuine transposition risk, and this one earned its test because it has real code. The other seven want **MockMvc slice tests** — which is what §3 prescribes for Tier 1 controllers anyway — and that is a different and larger unit of work than the unit tests in this phase. They should be listed under that heading rather than sitting in the Tier 2 unit-test backlog implying a cheap job.

**Observation: the journal endpoints carry no `@EndpointOwnership` at all.** Nine endpoints, zero annotations — so the entire manual journal surface, including post-to-ledger and reverse, is invisible to the endpoint inventory. Same shape as the three-of-four gap already noted on `BillingInvoicePaymentController`, but complete here. Worth closing while the capability strings are fresh, since `FinanceJournalServiceTest` already documents which capability guards each operation.

**Observation: the lifecycle endpoints disagree about where `companyId` comes from.** `void`, `validate`, `post`, and both detail reads take it as a query parameter; `create`, `update` and `reverse` take it from the request body. Both work — the service validates it either way — but four endpoints on one controller having two conventions is the sort of thing that makes a client wrapper subtly wrong.

**Finding: an idempotent replay re-sends the payment notification.** `payClient` guards the notification block only on the integration being present and `paymentId` being a `Number` — there is no `!replay` check. So a retried payment correctly does not pay twice and correctly answers 200, and then notifies again anyway.

The idempotency key exists so a retry is a no-op; this makes it a no-op that still notifies. A client retrying after a timeout produces one payment and two "payment sent" notifications to whoever the audience resolver picks. Gating the block on `!replay` is a one-line fix.

Two smaller shapes in the same handler, both silent rather than wrong: the replay flag is read with `Boolean.TRUE.equals(...)`, so a service that ever returned the string `"true"` would answer 201 to every replay and tell a retrying client it had paid twice; and the notification is skipped entirely when `paymentId` is not a `Number`, with no error and no log, while the payment still succeeds and still answers 201.

**Finding: `@Transactional` on `aggregateCompanyDate` is inert on every production path.** The class documents "one transaction per (company, businessDate) unit: a failure for one company/date never rolls back another", and `aggregateWithTrailingWindow` repeats it as "each date is its own transaction". Neither holds.

Both wrappers call `aggregateCompanyDate` directly on `this`. The application configures a bare `@EnableTransactionManagement` (`MainConfig`), so transaction management is **proxy-based** — and a self-invocation never passes through the proxy, so the annotation does nothing. Every external caller uses a wrapper rather than the annotated method:

| Caller | Entry point |
|---|---|
| `CompanyKpiAggregationJob` (nightly) | `aggregateWithTrailingWindow` |
| `CompanyInsightBackfillService` | `aggregateCompanyRange` |
| `CompanyInsightQueryService` | `aggregateCompanyRange`, 35 days |

So no path reaches `aggregateCompanyDate` through the proxy, and no transaction is started. Each `upsertBranchDaily` and each `rebuildCompanyDailyFromBranches` commits on its own. The specific exposure is the gap between them: if the rebuild fails after the branch rows are written, the company total no longer matches its branches, and nothing rolls back. That is precisely the invariant the annotation was placed there to protect.

**Severity is genuinely moderated by idempotency.** The aggregation upserts, and the nightly job re-closes a trailing window, so a transient partial heals on the next run — which is presumably why this has never been noticed. It matters for the backfill and the query-path call, where nothing re-runs behind them.

The fix is the standard one: move `aggregateCompanyDate` to a separate bean, or self-inject and call through the proxy. Either makes the documented guarantee true. Worth checking the same pattern elsewhere — a `@Transactional` method called from a sibling method in the same class is invisible unless someone looks for it.

**Observation: the insight query path aggregates 35 days synchronously.** `CompanyInsightQueryService` calls `aggregateCompanyRange(companyId, target.minusDays(34), target)` from a principal-authorized request, which is 35 dates × every branch of KPI reads and upserts inside a user-facing call, with no transaction and (per above) no rollback. Fine for a small tenant; worth measuring for a large one.

**Finding: the AI budget counts successes, so a failing provider is called without limit.** The enrichment loop reads:

```java
if (aiEnabled && candidate.role() == InsightRole.PRIMARY && enriched < aiBudget) {
    var enrichment = narrativeService.enrich(candidate);
    if (enrichment.isPresent()) { ...; enriched++; }
}
```

`enriched` increments only on success, and `CompanyInsightAiNarrativeService.enrich` is documented to swallow every failure and return empty. So when the provider is *enabled but degraded* — timing out, rate limiting, returning malformed JSON — no call increments the counter, `aiMaxInsightsPerRun` never engages, and **every** PRIMARY candidate triggers another attempt.

The cap is on successful narrations, not on calls made, which inverts what a budget is for: spend and latency are incurred per call. It compounds with `@Transactional` on `generateForCompany` — those attempts, each most likely a timeout, all happen inside one open database transaction, so a provider incident turns into long-held transactions across every company in the run.

The fix is to increment before the `isPresent()` check, so the budget counts attempts. Pinned by `aFailingAiProviderIsCalledOncePerCandidateBecauseTheBudgetCountsSuccesses`, which asserts three calls against a budget of one.

**Observation: a permanently broken rule set fails silently.** Each rule's exception is caught and logged at WARN, which is right — rules are independent and one bad query should not cost the whole run. But a rule that throws every time produces zero insights indefinitely with nothing escalating, and `generateForCompany` still returns cleanly. Worth a counter or a health signal on consecutive rule failures.

**Observation: AI enrichment is opt-out, not opt-in.** `CompanyInsightThresholds.defaults(...)` sets `aiEnrichmentEnabled = true`, and that is the path every company takes until someone saves settings — so AI spend can be incurred for a tenant that never asked for the feature. It is not unguarded (`CompanyInsightEngineService` also gates on a global kill switch and a per-run budget), but it compounds the earlier §2 finding that `company.insights.ai` is granted to Owners and never checked anywhere: the capability that appears to govern this does nothing, and the per-company default says yes.

**Limitation rather than defect: the default day boundary is Cairo for everyone.** `Company` carries no timezone column, so there is no per-company value to read and the literal is the only option available. Worth recording because every "today", every "no sales in N minutes" and every daily bucket in the insight module is cut on this boundary — a Gulf or European tenant has its trading day sliced at Cairo midnight until someone saves a settings row with a timezone of its own. The settings row can carry one; the default cannot.

**Observation: a zero debounce is permitted and silently drops concurrent movements.** `enqueue` floors the configured debounce at zero rather than one, and zero is a meaningfully different setting rather than just "no batching". The recompute job runs `readyCompanies()` → recompute → `markCompanyProcessed(companyId)`, and that UPDATE only marks rows whose `process_after` has already elapsed. With a positive debounce (default 10 minutes) a movement arriving mid-recompute pushes `process_after` into the future, so the row is deliberately left dirty and the next run picks it up — the debounce is doing correctness work, not just batching. With a debounce of zero, `process_after` is `now()`, the mark-processed sweeps it up, and that movement never reaches the insight. Nothing in the configuration prevents zero; worth a floor of one or a note on the property.

**Observation: the quarter window is a day longer than the pattern.** `WEEK`, `MONTH` and `YEAR` all compensate for the exclusive end — `minusDays(6)`, `minusDays(29)`, `minusYears(1).plusDays(1)` — giving exactly 7, 30 and 365 days. `QUARTER` is `minusMonths(3)` with no `plusDays(1)`, so it spans three calendar months *plus a day*. Harmless in isolation, but the previous-period comparison inherits the same shift, and nothing surfaces it without measuring.

**Observation: a negative previous total inverts the reported change.** `percentChange` guards on `previousValue == 0`, not `<= 0`. Sales totals can go negative when returns outweigh sales in a period, and dividing by a negative previous flips the sign — recovering from −100 to +100 is reported as **−200%**, a strong improvement shown as a collapse. Widening the guard to `<= 0` would fold it into the same +100% convention already used for zero. Also worth knowing: that convention is flat, so a first sale of 5 and a first sale of 50,000 both read +100%. And the response currency is the literal `"EGP"` for every tenant, the same shape as the hardcoded `stockPolicy` in the offline bootstrap payload.

- ~~`PublicCatalogService`~~ — `PublicCatalogServiceTest` (11 cases). Thin by design, but it is the only service reached without authentication, so the tests pin the one thing it does have: a `tenantCode` is resolved to a `tenantId` and every subsequent query is scoped to the resolved id, with an unresolvable code returning empty rather than querying on null. That fail-closed guard is the whole isolation story for anonymous traffic and is one deleted line from being a null-scoped query. **Checked and clean:** the two methods taking a raw tenant id — `getTenantInfoById` and `updateTenantInfo` — are not anonymously reachable. `PublicCatalogController` exposes only the four code-scoped reads; the id-based pair sits behind `AdminPublicCatalogController`, which asserts `company.settings.read` and `company.settings.edit` respectively.

**Fifth bug: settling an already-settled damaged item posts a second settlement.** **Not fixed** — one line, but it changes an endpoint's response, so it is left for a call.

Nothing stops a repeat settlement:

- `DamagedItemService.settleDamagedItem` loads the item and has `paid` in hand, but never reads it;
- `DbPosDamagedList.updateDamagedItemPaymentStatus` filters on `DId`, `branchId` and `COALESCE("Status",'POSTED') = 'POSTED'` — there is **no `AND "Paid" = false`** — so setting `Paid = true` on an already-paid row still updates one row and returns `true`;
- `updated == true` is the only condition guarding the finance enqueue.

Two calls to the settle endpoint therefore produce two settlement postings for the same write-off, each for the full amount. Unlike the earn and redeem paths there is no idempotency key downstream to catch it. The fix is either `AND "Paid" = false` in the UPDATE or an early return when `item.isPaid()`; the second is better, because it also stops the endpoint answering `true` to a settlement it did not perform. Pinned by `settlingAnAlreadySettledItemPostsASecondSettlement`.

**Observation: deleting a damaged item leaves its finance posting behind.** `deleteDamagedItem` removes the row and nothing else — no stock returned, no reversing entry queued. If the write-off had already posted, the journal entry survives with nothing to explain it. Worth deciding whether delete should be available at all once an item has posted, given `Status`/`ReversedAt`/`ReversalReason` columns already exist on the table for a reversal flow.

**Correction: `LegacyInventoryBackfillService` is a repository, not a service.** It was listed in Tier 2 as a service to unit-test, but it holds two `JdbcTemplate`s and writes raw SQL directly; §6 already says classes of that shape want Testcontainers rather than mocks, and a mocked test here would assert SQL strings. **Removed from the Tier 2 unit-test list** and left for the integration tier.

Reading it did surface something worth recording. `normalize` does not preserve which legacy price column is which — it sorts the three by magnitude:

```java
int retailPrice = Math.max(firstPrice, Math.max(secondPrice, thirdPrice));
int buyingPrice = Math.min(firstPrice, Math.min(secondPrice, thirdPrice));
int lowestPrice = firstPrice + secondPrice + thirdPrice - retailPrice - buyingPrice;
```

The sum-minus-max-minus-min trick correctly yields the median, duplicates included. But the inputs are `rPrice`, `lPrice` and `bPrice` — retail, lowest and buying — and their identity is discarded: whichever is largest becomes retail and whichever is smallest becomes cost. For well-ordered legacy rows this is a no-op. For a product sold below cost — bought at 10,000, clearing at 8,000 — it silently swaps them, and a 2,000 loss migrates as a 2,500 profit. Whether that can occur depends on whether the legacy UI enforced the ordering, which is worth confirming before the next tenant is migrated; margin reports and `PriceRecommendationCalculator` both consume these columns.

**Observation: the sales PDF loads its font only from `C:\Windows\Fonts`.** `registerPdfFonts` probes `tahoma.ttf`, `arial.ttf` and `segoeui.ttf` at absolute Windows paths, and `findReadableFont` returns null when none is readable — at which point `useFont` is simply skipped. The export is built for Arabic: it installs the ICU bidi splitter and reorderer and sets `defaultTextDirection(RTL)`, and the stylesheet asks for the `SalesPdfArabic` family that only that `useFont` call registers. On any host without those exact files — the `ubuntu-latest` CI runner included — the font silently does not register and Arabic product names fall back to whatever the renderer has, with no error and no log line. Worth either bundling a font as a classpath resource or failing loudly when none resolves.

**Finding: `markPaidByExternalOrderId` discards its row count — and this is the second place.** Open question 4 records that `BranchSubscriptionService.markPaidByExternalOrderId` throws away the row count from its UPDATE. `InvoiceService.markPaidByExternalOrderId` does exactly the same thing: `DbBillingWriteModels.updateInvoiceStatusByExternalOrderId` returns an `int` deliberately, and the service ignores it and returns `void`. So a provider callback carrying an order id that matches no payment attempt marks nothing paid, raises nothing, and logs nothing.

Two occurrences of the same shape in the settlement path makes it a pattern rather than an oversight, and it is worth resolving as one decision. Leniency is defensible for webhook processing — an unmatched event should not poison the queue — but by the time either method runs the customer has already paid, so a silent no-op leaves a settled invoice open and ageing into dunning. Logging the zero-row case in both would cost nothing and turn an invisible failure into a searchable one. Pinned by `anExternalOrderIdMatchingNoInvoiceIsIndistinguishableFromSuccess`.

**Finding: the offline cashier-permission payload fails open.** `BootstrapDataService.fetchRealCashierPermissions` wraps the real capability lookup in `catch (Exception)` and, on any failure, returns a hardcoded list that **grants** `pos.offline.sync`. A capability service that is down, a principal that cannot be resolved, and a genuine grant all produce the same answer, and the only trace is a `log.error`.

The blast radius is limited — the server re-checks authority when the batch is actually uploaded, so this is a misleading client payload rather than an open door, and the till may be told it can sync and then be refused. But a permissions response assembled inside a catch block should fail closed, and an outage should not be indistinguishable from a grant. Denying both capabilities in the fallback would be a one-line change with no downside beyond a till showing offline mode as unavailable during an outage — which is the truthful answer. Pinned by `cashierPermissionsFailOpenWhenTheCapabilityLookupThrows`.

**Observation: bootstrap reads write.** Requesting `PRODUCTS` or `PRICES` calls `legacyInventoryBackfillService.backfillBranchProducts`, so a device polling for a catalogue mutates the database. It sits after the up-to-date short-circuit, so a fleet of current devices does not re-run it — but a read endpoint with a write side effect is worth knowing about. Same shape as `LoyaltyService.estimate` creating an account (§0f).

**Observation: five of seven bootstrap types ignore paging entirely.** `PAYMENT_METHODS`, `POS_SETTINGS`, `CASHIER_PERMISSIONS`, `TAXES` and `DISCOUNTS` go through `staticPage`, which hardcodes `hasMore=false` and `nextCursor=null` and never looks at the page size the method carefully computed. A company with thousands of discounts gets all of them in one response whatever the device asked for. Relatedly, `posSettings` prepends five server-configured values and then appends the stored rows with no key reconciliation, so a stored row sharing a key produces two entries with the same key and different values, and `stockPolicy` is the literal `"WARN"` for every tenant.

**Finding: the offline window is advertised but never enforced.** `maxOfflineHours` is stored per device and returned to the client, but `validateDeviceForOfflineSync` never compares it against how long the device has actually been offline — the service says so in a TODO, and `OfflineOrderValidationService.validateBatch` carries the matching TODO for `offlineStartedAt`. So the limit is a number the server tells the device and then declines to check. A till disconnected for a week is admitted exactly like one that dropped out an hour ago, and its stale prices, stale product catalogue and stale shift all sync in. Both halves of the check exist in data — `offlineStartedAt` arrives on the upload request and `maxOfflineHours` is on the device row — so this is unfinished rather than difficult. Pinned by `theOfflineWindowIsNotEnforcedByThisGate`.

**Observation: the new-device registration response is constructed, not read back.** On the existing-device branch, `registerDevice` reports the persisted `status`, `allowedOffline` and `maxOfflineHours`. On the new-device branch it reports the literals `ACTIVE`, `false` and the properties default, because `insertDevice` returns only the id and nothing reads the row back. If the table's column defaults ever disagree with those literals the client is told something untrue — and `allowedOffline` is the load-bearing one, since it is exactly what the admission gate rejects on. Relatedly, `registered_by` is passed `null` (a TODO), so the device row records who registered it nowhere; the audit message is the only trace.

**Observation: `DEVICE_BLOCKED` covers two different states.** `BLOCKED` means an admin revoked the till; `INACTIVE` means it was never activated. They share one error code, so the client cannot tell a support conversation from a setup step without parsing the message.

Remaining:

~~`InvoiceService`~~, ~~`SalesAnalyticsService`~~, ~~`DamagedItemService`~~, ~~`FixAreaService`~~, ~~`LegacyInventoryBackfillService`~~ (reclassified — see correction above), ~~`CompanyKpiAggregationService`~~, ~~`CompanyInsightEngineService`~~, ~~`InsightDirtyQueueService`~~, ~~`CompanyInsightSettingsService`~~, ~~`UserPerformanceService`~~, `InventoryTemplateMetadataService`, ~~`PublicCatalogService`~~, plus the offline-sync services, **now all covered**: ~~`BootstrapDataService`~~, ~~`PosDeviceService`~~, ~~`OfflineOrderValidationService`~~. (`InvoiceCreationService`, `PaymentCreationService`, `InventoryMovementService` and `FinancePostingService` were on this list and have been removed — they are empty placeholders with no callers; see the correction above.)

**Correction: "~11 Inventory controllers without tests" was stale.** Of the fourteen, six already have controller-level coverage — `InventoryAdjustmentControllerTest`, `InventorySupplierReturnControllerTest`, `InventoryOperationControllerTest`, `InventoryV2ApiContractTest`, `InventoryWorkspaceIntegrationTest` and `InventoryTransactionEndpointIntegrationTest`. The real figure was eight, and `InventoryProductImportController` — the densest of them at sixteen distinct authorization or routing decisions — is now covered too, leaving seven.

**Finding: `previewRows` reads any batch id, including another branch's.** This controller is otherwise careful about the branch, and that is what makes the gap visible. Four of its five batch-addressed endpoints verify that the batch belongs to the caller's branch, in three different ways: `batchSummary` compares `summary.branchId()` inline and answers `IMPORT_BATCH_NOT_FOUND`; `downloadErrorReport` delegates to `errorReportService.assertBatchAccess(companyId, branchId, batchId)`; `fileDownloadUrl` passes the branch into the service; `history` is branch-scoped in its query.

`previewRows` does none of them. It asserts `inventory.item.read` for the caller's own branch — which passes legitimately — and then calls `validationService.rows(companyId, batchId, status, page, size)`, a signature that has no branch parameter at all. So a cashier can page through a sibling branch's imported product rows by supplying that batch id, while being refused the *summary* of the same batch.

Two things distinguish this from §0g and make it worth its own entry. First, the mechanism is different: §0g is an authorization-scope bug, where a null branch silently widens the check. Here the capability check is correct — it is the data access underneath that is unscoped, a plain unchecked object reference. Second, the payoff is larger than what it sits next to: the summary being protected is a row-count tally, whereas the rows it hands over are the imported product records themselves, purchase costs and selling prices included, which is exactly the data `inventory.pricing.cost.read` exists to gate elsewhere in this same controller.

The fix is three lines and already written twice in the same file — either resolve the summary first and compare the branch, as `batchSummary` does, or give `rows` the branch and scope the query, as `history` does. The latter is better: a branch predicate in the SQL cannot be forgotten by the next endpoint that calls `rows`. Pinned as-is by `previewingRowsDoesNotCheckTheBatchBelongsToTheBranch`, which asserts the current unscoped call so the test fails the moment it is fixed.

**Observation: `confirmImport` asserts one more capability than it declares.** Its `@EndpointOwnership` names `inventory.draft.submit`; the method requires `inventory.draft.create` as well. Separately, `fileDownloadUrl` carries no `@EndpointOwnership` at all while asserting `inventory.item.read` — the only endpoint in the controller without one. Neither affects runtime behaviour, since the annotation enforces nothing, but both make the endpoint inventory under-report what the API actually demands, which is the inventory's whole purpose.

**Finding: under shipped role seeding, only `Owner` can open the draft approval queue.** `InventoryDraftApprovalController.authorizeChecker` asserts three capabilities, not one: `inventory.draft.read`, the decision capability for the endpoint, and `inventory.pricing.cost.read`. The third is a defensible product decision — an approval screen shows the purchase cost of what is about to be posted, so approving implies cost visibility — but it collides with how the capabilities are actually granted.

V191 seeds the queue for `BranchManager`: `inventory.draft.read`, `create`, `edit`, `submit`, `cancel`, `approve` and `reject`, all at branch scope. It does not grant `inventory.pricing.cost.read`, and nothing else does either — that capability is granted in V101 to `Owner` and `Accountant` only, and `Accountant` has no `inventory.draft.approve`. So the role the feature was built for is refused on the third assertion of every endpoint in the controller, and the only role that can list, open, approve or reject is `Owner`. This is a seeding gap rather than a code defect, and which half is wrong is a product call: either the approval screen should not show cost, in which case the assertion goes, or `BranchManager` needs the grant — which widens what that role sees everywhere else `cost.read` is checked, including smart pricing. The same prerequisite makes `InventoryProductImportController.downloadTemplate` inaccessible to `BranchManager` for the same reason.

**Finding: `inventory.draft.reject` cannot stand alone — rejecting also requires `approve`.** The controller gates `reject` on `inventory.draft.reject` and never consults `inventory.draft.approve`, which reads as a deliberate split: a reviewer who can send work back without being able to post it. The service disagrees. `InventoryDraftService.reject` calls `requireApprovalCapabilities`, which asserts `inventory.draft.approve` and `inventory.pricing.cost.read` — so a principal holding reject without approve passes the controller and is refused one layer down.

Nothing shipped exercises this, because V191 seeds both to `BranchManager` together, so it is latent in the same way the payroll question turned out to be. But the two capabilities were declared separately on purpose, and the service quietly collapses the distinction. Either `requireApprovalCapabilities` should assert the capability its caller actually named, or `inventory.draft.reject` should be retired as a distinction that is not real. Pinned by `rejectingIsGatedOnTheRejectCapabilityAndNotOnApprove`, which records the controller half.

**Observation: `approve` re-checks capabilities after the maker-checker rule, `reject` before it.** `InventoryDraftService.reject` calls `requireApprovalCapabilities` first, then loads the draft. `approve` loads the draft and applies the maker-checker rule first, re-asserting only afterwards. The controller gate makes this unreachable in practice, but the orderings disagree, and on the `approve` path an unauthorized maker would be told `INVENTORY_DRAFT_MAKER_CHECKER_REQUIRED` — a 409 confirming the draft exists and that they made it — rather than a 403.

**The counter-example to §0g, worth having in writing.** `InventoryDraftApprovalController.updatePolicy` passes `null` as the branch, exactly the shape §0g is about — and here it is correct. `inventory.draft.policy.manage` is declared `scope_type='company'` (V191), which is precisely the condition the §0g rule names, and V191 grants it to `Owner` at company scope only, so the null cannot resolve to a caller's own branch and admit a branch-scoped grant. The service then re-asserts the same capability with the real branch, and the real branch still reaches the write. This is the resolve-then-authorize idiom the fix-area endpoints should copy. Pinned by `changingThePolicyIsCheckedWithANullBranchBecauseTheCapabilityIsCompanyScoped`, so that a later change to the declared scope type is not silently safe.

**`InventoryCatalogController` is the controller the rest should be read against.** It does both halves of the thing §0g's casualties do not. `authorize` calls `TenantScopeGuard.requireScope` with the client's company and branch, then passes the *resolved* pair to the capability check — so a branch id in the query string is a request, not an assertion. Then every write endpoint stamps the resolved scope back over the request body (`request.setCompanyId(scope.companyId())`, `setBranchId(...)`) before handing it on, so a forged tenant in the JSON cannot survive into the service. Both are pinned, because the second looks redundant and is not: without it the capability check would still be right and the write would still land in the wrong tenant.

It is also where the null branch is unambiguously fine: `scope.branchId()` can be null, but that null is what the guard *resolved* — the principal is a company-level user with no branch — rather than a null the endpoint wrote into the call itself. That distinction is the whole of §0g.

**Finding: cost is gated on the edit path and not on the create path.** `updateProduct` passes `canViewCost(principal, scope)` into the service as `allowCostChange`, and `InventoryCatalogService.update` zeroes `buyPrice` and nulls every unit `purchasePrice` when it is false — so `inventory.pricing.cost.read` is being used as a write gate, not only a read gate. `createProduct` does neither. It never consults `hasAuthenticatedCapability` at all; it serialises the request, cost fields included, into the draft payload, and when the checker approves, `InventoryDraftService.postCatalog` calls `catalogService.create(request, actor.name(), true)` with `allowCostChange` hardcoded. A maker who cannot see cost can therefore set it, and the number posts verbatim — and `InventoryClerk` is exactly that principal, granted the draft capabilities by V191 and denied `cost.read` by V101.

What keeps this a consistency gap rather than a hole is the checker: every approver is required to hold `cost.read`, so a human who can see the number reviews it before it posts, and the hardcoded `true` is defensible on precisely that ground, since the actor at that moment is the checker. The edit path simply declined to rely on that review and the create path relies on it entirely. Worth settling one way: either cost is capability-gated everywhere it is written, or the maker-checker review governs it and `updateProduct` is being needlessly strict. Pinned by `creatingAProductNeverConsultsCostVisibility`.

**Checked and clear: `metadata` is not redacted, and does not need to be.** It was the obvious candidate — it is the one read endpoint with no `redactCostIfRequired` call — but the underlying query returns brands, tags, units of measure, templates, classifications, and a `productOptions` list of id, name, SKU and item type. No cost column anywhere. Recorded as verified rather than left as a suspicion, with a test that says so, so that adding a cost field to that payload later trips something.

**Finding worth generalising: a capability check inside a `StreamingResponseBody` cannot refuse anything.** `InventoryAuditController` looks lopsided — `search` and `analyzeWithAi` check nothing in the controller, while both exports check twice — and both halves are right for the same reason. The synchronous endpoints can delegate safely: `InventoryAuditService.search` calls `authorize` before touching the read model, and because the response is assembled and returned in one go, a refusal there is still a clean 403. The exports cannot. `heavyOperations.stream` hands back a body that runs *after* the controller returns and after the 200 and its `Content-Disposition` have gone to the wire, so the identical `authorize` / `authorizeCostDisclosure` pair inside `writeExcel` and `writePdf` fires far too late to refuse anything — by then the client is already receiving a file. `authorizeExport` in the controller is therefore load-bearing rather than duplication.

That generalises: **every endpoint returning a `StreamingResponseBody` needs its authorization in the controller, before `heavyOperations.stream` is called, regardless of what the writer does inside.** The same shape holds in `FinanceDailyCashClosingReportController` and `InventoryProductImportController.downloadErrorReport`, both of which already check first. It is worth a mechanical guard in the same style as `NullBranchCapabilityScopeContractTest` — scan for methods returning `StreamingResponseBody` and require an `assert*Capability` call textually before the `stream(` call — because the failure is invisible in testing: the service check *does* run, it just runs after the response has been committed, so a unit test of the service passes and the endpoint still leaks the file.

**Related asymmetry, and a deliberate one: the audit gates cost two ways depending on where the data goes.** On screen, a caller without `inventory.pricing.cost.read` still gets rows, with cost columns nulled and `costVisible` false. In an export or an AI analysis they get a 403. A spreadsheet leaves the building and a prompt leaves the tenant, so the redact-versus-refuse split tracks that rather than the data. Recorded as correct, with tests on both sides, because it otherwise reads as an inconsistency.

**Observation: `withdraw` borrows `inventory.draft.submit`, not `cancel`.** In `InventoryDraftController`, withdrawing a draft from the approval queue is gated on the submit capability — withdrawing is un-submitting, so the permission to put a draft in front of a checker is the permission to take it back. Cancelling ends the draft and has its own capability. This reads like a typo and is not; pinned so it stays deliberate. Likewise `clone` is gated on `inventory.draft.create`, since a clone is a new draft rather than a read of the old one.

**Observation: damage has no capabilities of its own.** `InventoryDamageController` gates recording on `inventory.adjustment.create` and reversal on `inventory.adjustment.edit`. There is no `inventory.damage.*` family, so anyone who can adjust stock can write it off as damaged. Defensible — a write-off *is* an adjustment with a reason — but it means the two cannot be granted apart, which is worth knowing before someone assumes they can.

**Observation: `@EndpointOwnership` coverage is patchy across this block.** Of the nine endpoints on `InventoryDraftController`, only `create` and `update` carry the annotation. `InventoryProductImportController.fileDownloadUrl` carries none while asserting a capability, and `confirmImport` declares one of the two it asserts. Since the annotation enforces nothing at runtime, the cost is entirely to the endpoint inventory's accuracy — which is the only thing it is for.

Controllers: **the Inventory block is now complete** — all fourteen have controller-level coverage. Remaining: `HRController`, `AttendanceController`, `PayrollController`, ~~`ClientTradeInController`~~, `ClientAccountController`, `SupplierReceivableController`, `SupplierOpenItemsController`, `ProductController`, `CategoryController`, `OfferController`, and the nine Finance controllers — ~~`FinanceJournalController`~~ and ~~`FinanceDailyCashClosingReportController`~~ done; the remaining **seven are reclassified** as MockMvc work rather than unit-test work, for the reason recorded above.

### Tier 3 — lower risk

AI tool services (`SalesAiToolService`, `ShiftAiToolService`, `SupplierAiToolService`, `InventoryAiToolService`, `CustomerAiToolService`), `AiCostTrackingService`, `AiPromptPolicyService`, `AiResponseSanitizerService`, `AiMemoryService`, `AiThinkingService`, `AiFunctionCallingService`, `AiInsightCacheService`, audit services (`PricingAuditService`, `PlatformAdminAuditService`, `ProductImportAuditService`, `PayrollAuditService`, `FinanceAuditService`, `CustomerBehaviorAuditService`, `AiToolAuditService`), DataVisualization controllers, `WebAdminController`, catalog controllers.

Audit services are Tier 3 by blast radius but note they are *evidence* — if an audit write silently fails, the loss is only discovered when someone needs the record.

---

## 3. Test design per tier

### Tier 1 services — plain Mockito unit tests

Follow `InventoryDraftServiceTest` and `CreditControlServiceTest`: no Spring context, constructor injection, `mock()` for collaborators. Fast, and they fail for the reason named in the test.

For each Tier 1 service, the cases that earn their place:

- **The happy path**, asserting the *side effects* — which collaborator was called with what — not just the return value.
- **Every guard clause**, one test each, asserting the specific `ApiException` code. Codes are part of the API contract; the mobile client branches on `POS_SHIFT_MISMATCH` today.
- **The rollback boundary.** For anything writing across more than one table, assert that a mid-way rejection leaves nothing behind. `ApiException extends RuntimeException`, so `@Transactional` rolls back by default — that is load-bearing and currently unasserted anywhere.
- **Idempotency**, wherever a key exists. Second call with the same key must not double-post.
- **Authorization**, for the four security services: a capability the caller lacks must deny, and denial must be the default when capabilities are absent rather than empty.

### Tier 1 controllers — MockMvc with `@MockitoBean`

Follow `CompanyCreationIntegrationTest` (post-repair) and `BranchControllerTest`. Per controller:

- 400 on payload validation failure, asserting `VALIDATION_FAILED` and the specific `details` entries.
- 401/403 on missing or insufficient capability.
- The success path, asserting status and the response body fields the clients actually read.
- Each domain rejection mapped to its documented code and HTTP status.

**Webhook controllers additionally need:** signature/HMAC rejection, replayed event id, and a malformed body. `BillingPaymobWebhookControllerTest` already exists and is the template — `BillingFawryPayWebhookController` should mirror it case for case.

### Tier 2 and 3

Same patterns, lower density: happy path, each guard, and one failure mode per external dependency. Do not chase branch coverage in AI tool services — they mostly marshal calls to a provider, and tests there mostly restate the implementation.

---

## 4. Phasing

Each phase is independently shippable and leaves the build green.

| Phase | Work | Why this order |
|---|---|---|
| **0** | Add JaCoCo. Report only, no gate. Publish the baseline. Decide and document the `postgres` group's CI status. | Everything after this is guesswork without it. The baseline number also stops this plan's estimates from being the source of truth. |
| **1** | Tier 1 auth + POS sale: `AuthenticateController`, `OrderController`, `OrderService`, `PosSalePostingService`. | Highest traffic, highest cost of defect, and the offline client now depends on `PosSalePostingService`'s error codes. |
| **2** | Tier 1 billing: the five billing services, four billing/subscription controllers, and the Fawry webhook. | Money in and out, and the Fawry/Paymob asymmetry is a concrete known gap. |
| **3** | Tier 1 authorization: the four security services, the eight `PlatformAdmin*Service` classes. | Cross-tenant. Pairs naturally with the existing `TenantIsolationAuthorizationTest`. |
| ~~**4**~~ | **Complete.** Tier 1 remainder, in order: `WhatsAppTokenEncryptionService`, `FinanceJournalService`, `LoyaltyService`, `PayrollStateMachineService`, `BillingInvoicePaymentController`, `FinanceProjectionService`, `FinanceSetupService`. | Journal first: the only one that writes to the ledger, and the reversal path was the last untested place where a lost race could have moved account balances. Loyalty second, on the plan's own "points are money" note — the right instinct, as §0d shows. Setup last and deliberately so: the largest of the seven, and by then `FinanceJournalServiceTest` had already exercised its `accountExists`/`getAccountById` contract from the outside, which is what made the postable-leaf gap (§0e) visible. |
| **5** | Tier 2 services, then Tier 2 controllers. | |
| **6** | Turn on a JaCoCo gate at the level Phase 5 actually reached, ratcheting only. | A gate set before the work is a gate that gets disabled. |
| **7** | Tier 3, opportunistically. | |

---

## 5. Conventions to hold to

Taken from the tests already in the repo, so new work matches:

- Unit tests: plain JUnit 5 + Mockito, no Spring context. Constructor injection, `mock()` per collaborator.
- Integration tests: extend `AbstractIntegrationTest`, `@MockitoBean` for boundaries, MockMvc for the HTTP contract.
- One behaviour per test; the method name states the behaviour, not the method under test.
- Assert error *codes*, not messages. Messages are prose and will be reworded; codes are contract.
- **Do not stub a method the production code does not call.** The `CompanyCreationIntegrationTest` NPE was exactly this — a stub on `createBranch` while the service called `createFirstBranch`, so the mock returned null and the service blew up. A stale stub fails as a confusing 500, not as a clear test failure.
- Prefer `verify(...)` on the collaborator over asserting a return value, wherever the point of the code is its side effect.

---

## 6. What this plan deliberately excludes

- **Chasing a coverage percentage.** The target is the Tier 1 list, not a number. A high percentage with the sale path untested would be worse than the status quo, because it would look safe.
- **Tests for DTOs, records, enums and getters.** No behaviour, no test.
- **Rewriting the 278 existing tests.** Some are narrow, but narrow and passing beats broad and absent. Widen them when touching the class for another reason.
- **Repository/`Db*` classes.** These are SQL; they want Testcontainers integration tests, which is a separate decision gated on Phase 0's CI outcome.

---

## 7. Open questions

1. ~~**Should the `postgres` group run in CI?**~~ **Closed.** Yes, and it does — `.github/workflows/ci.yml` runs a dedicated `backend-integration` job with the exclusion cleared. Phase 0 is complete: JaCoCo is wired in `pom.xml` as report-only (`target/site/jacoco/index.html`), no gate, per the plan's intent.
2. **Is there an existing coverage expectation** from the production-readiness docs that this should be measured against?
3. **`OpenItemsControllerTest` covers which controller?** There are `OpenItemsWriteController` and `OpenItemsReconciliationController` in main and no `OpenItemsController` — worth confirming the test still points at live code before counting it as coverage.
4. **A failed subscription activation is silent — and so is a failed invoice settlement.** `BranchSubscriptionService.markPaidByExternalOrderId` discards the row count from its UPDATE, so an `externalOrderId` matching no subscription is indistinguishable from a successful activation. Covering `InvoiceService` found the identical shape in `InvoiceService.markPaidByExternalOrderId`, whose repository method also returns a row count that the service throws away. **Two occurrences make this a pattern to resolve once, not twice.** Leniency is defensible for webhook processing — an unmatched event should not poison the queue — but the customer has already paid by the time either runs, so the failure modes are a subscription that never activates and an invoice that stays open and ages into dunning. Logging the zero-row case in both would cost nothing. Behaviour is pinned as-is in `BranchSubscriptionServiceTest` and `InvoiceServiceTest` rather than changed unilaterally.
5. **Estimate.** Tier 1 is roughly 35 classes at 6–12 cases each. That is substantial, and worth sizing properly once Phase 0 shows which of them are already exercised indirectly.
