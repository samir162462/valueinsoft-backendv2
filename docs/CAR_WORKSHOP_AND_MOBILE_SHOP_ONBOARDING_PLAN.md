# Car Workshop and Mobile Shop Ready-Onboarding Plan

Status: Implemented; live payment-provider E2E matrix pending
Scope: Backend and frontend  
Database: PostgreSQL; all database changes must be delivered through Flyway  
Primary packages: `car_workshop`, `mobile_shop`

## Implementation tracking

- [x] Flyway workshop template, business line, product templates, attributes, and taxonomy version.
- [x] Canonical package resolution and package-derived first/additional branch creation.
- [x] First-branch billing provisioning and onboarding state transitions.
- [x] Category snapshot provenance and version-2 persisted-category behavior.
- [x] Package-derived inventory template and product-import defaults.
- [x] Frontend package-aware branch, onboarding, inventory, category, POS, and repair behavior.
- [x] Existing-tenant audit and safe remediation path.
- [x] Backend, frontend, and empty-PostgreSQL Flyway automated verification.
- [x] Production hotfix: onboarding status constraint accepts `awaiting_payment` and `completed` (Flyway V217).
- [x] Standard current-year finance calendar is created through December 31 when onboarding or billing finds no configured calendar (Flyway V218); locked/custom calendars remain protected.
- [ ] Live unpaid/paid end-to-end matrix against a configured payment provider and deployable runtime.

Items are checked only after the corresponding implementation and focused verification are complete.
The remaining live matrix is intentionally not marked complete by unit/service tests; it requires environment credentials and real provider callbacks.

## 1. Objective

When a company selects Car Workshop or Mobile Shop during onboarding, its first branch must be operationally prepared through the existing platform capabilities. The owner should not have to wait for manual platform configuration or receive mobile-specific defaults for a workshop.

Ready onboarding means that the company has:

- The correct business package and company template.
- A correctly typed first branch.
- A completely provisioned tenant schema.
- Owner access to the company and first branch.
- Default finance and branch configuration.
- Package-appropriate categories shared by POS, inventory, catalog, and import workflows.
- Package-appropriate inventory product templates.
- A clear, valid billing state.
- A completed onboarding state only after all required checks pass.

The plan deliberately reuses the current POS, inventory, client, supplier, finance, import, category, billing, and repair-area capabilities. It does not introduce a separate automotive application.

## 2. Source-of-truth model

| Source | Responsibility |
| --- | --- |
| Business package | Business identity, default company template, default taxonomy, inventory business line, terminology |
| Commercial plan | Entitled screens and capabilities |
| Company template | Operational defaults for existing modules and settings |
| Branch category snapshot | Branch-local category customization |
| Inventory product template | Default fields and dynamic attributes for a product class |
| Billing entitlement | Whether a branch may enter the operational application |
| Onboarding state | Provisioning progress, readiness, and blocking reason |

Business packages must not override commercial-plan restrictions. For example, the current Starter plan permits basic POS, catalog, item management, categories, and clients, but does not permit supplier management. A Starter workshop must be ready for all entitled functions without receiving Pro-only functions.

## 3. Investigation findings

### 3.1 Existing capabilities to reuse

- `public.business_packages` already contains `mobile_shop` and `car_workshop`.
- Package groups, categories, and subcategories are already modeled.
- Tenant assignment and branch category snapshot provisioning already exist in `BusinessPackageCatalogService`.
- Tenant schemas already contain modern inventory, POS, finance, HR, reporting, and related foundations.
- POS already prefers the backend taxonomy before its hardcoded fallback groups.
- Inventory supports `PRODUCT`, `SERVICE`, `CONSUMABLE`, and `NON_STOCK` item types.
- Dynamic inventory product templates and attributes already exist.
- Bulk product import already supports validation, confirmation, history, and error reporting.
- POS quick items already create non-stock service products for custom labor or service charges.
- Fix Area already supports clients, problems, dates, fees, statuses, parts consumption, and checkout.

### 3.2 Confirmed gaps

| Gap | Current behavior | Result |
| --- | --- | --- |
| First-branch business type | `CompanyService` calls the branch overload without the selected package; that overload ultimately defaults to `Mobiles` | A workshop can be created as a mobile branch |
| Additional-branch business type | The frontend initializes `branchMajor` to `Mobiles` and allows a tenant branch to select an unrelated type | Branch metadata can contradict the tenant package |
| Workshop company template | `car_workshop` uses `service_office`, whose inventory module is disabled | The package conflicts with selling and consuming parts |
| Automotive inventory templates | Template metadata covers Mobile, Gold, and Chemical; no automotive line exists | Workshop inventory template selection is empty |
| Mobile spare-parts template | Mobile categories include spare parts, but templates only cover device and accessory | Repair parts lack an appropriate template |
| Product import defaults | Blank business line and template values default to `MOBILE/mobile_device` | Workshop imports can create incorrectly classified products |
| Category provenance | Branch snapshots do not record source package/configuration version or whether the branch was customized | Safe upgrades and merge decisions are difficult |
| Category product injection | `CategoryService` dynamically injects uncategorized products using mobile-era mappings and does not persist the result | Category behavior can differ between reads and modules |
| Onboarding completion | Bootstrap creates `in_progress`; finalization verifies the row exists but does not mark it complete or activate the tenant | New companies remain in onboarding indefinitely |
| First-branch billing | Only billable additional branches ensure a pending subscription; the first branch has no subscription row | The frontend evaluates the branch as inactive |
| Repair-area terminology | The data contract is named around phones and IMEI | It cannot be presented honestly as automotive without aliases |

### 3.3 Important code evidence

Backend paths are relative to this repository. Frontend paths are relative to `C:\Web\ValueINSoft Web\VLS\Valueinsoft`.

- Company onboarding and first branch:
  - `src/main/java/com/example/valueinsoftbackend/Service/company/CompanyService.java`
  - `src/main/java/com/example/valueinsoftbackend/Service/branch/BranchService.java`
  - `src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbBranch.java`
- Business packages and category snapshots:
  - `src/main/java/com/example/valueinsoftbackend/Service/BusinessPackageCatalogService.java`
  - `src/main/resources/db/migration/V28__business_package_catalog_foundation.sql`
  - `src/main/resources/db/migration/V29__business_package_category_catalog_seed.sql`
- Company templates and plan policies:
  - `src/main/resources/db/migration/V9__configuration_commercial_template_foundation_seed.sql`
  - `src/main/resources/db/migration/V26__package_plan_feature_catalog_seed.sql`
- Inventory template metadata:
  - `src/main/resources/db/migration/V33__inventory_template_attribute_foundation.sql`
  - `src/main/resources/db/migration/V34__inventory_move_modern_runtime_to_tenant_schema.sql`
- Product import defaults:
  - `src/main/java/com/example/valueinsoftbackend/Service/product/ProductImportTemplateService.java`
  - `src/main/java/com/example/valueinsoftbackend/Service/product/ProductImportConfirmService.java`
- Billing activity:
  - `src/main/java/com/example/valueinsoftbackend/Service/SubscriptionService.java`
  - `src/main/java/com/example/valueinsoftbackend/DatabaseRequests/DbModernSubscription.java`
- Tenant completion:
  - `src/main/resources/db/migration/V215__complete_new_company_tenant_provisioning.sql`
- Frontend package and category consumers:
  - `src/Screens/CreateCompany.js`
  - `src/Screens/AddBranch.js`
  - `src/domains/inventory/utils/companyInventoryTemplates.js`
  - `src/domains/pos/sales/utils/posCategoryUtils.js`
  - `src/domains/category/utils/categoryPayload.js`

## 4. Readiness contract

Introduce one idempotent readiness evaluation used after initial provisioning, retry, payment completion, and operational repair.

### 4.1 Required gates

A company may become `active/completed` only when all applicable gates pass:

1. Tenant exists and is assigned to the selected active business package.
2. Tenant uses the correct effective company template.
3. Tenant schema exists and reports the required provisioning version.
4. First branch exists and belongs to the tenant.
5. First branch business type was derived from the tenant package.
6. Required legacy branch tables and modern tenant tables exist.
7. Owner has the company role and first-branch assignment.
8. Finance accounts and required mappings exist.
9. Branch category snapshot is non-empty, structurally valid, and sourced from the package.
10. Package inventory templates are available in the tenant schema.
11. Effective configuration enables only modules allowed by both the template and commercial plan.
12. Branch billing entitlement is active.

### 4.2 Readiness states

Use existing tenant and onboarding structures wherever possible:

- `in_progress`: provisioning is currently executing.
- `awaiting_payment`: system provisioning passed, but branch entitlement is not active.
- `ready`: all gates passed; tenant may be activated.
- `failed`: a named provisioning gate failed and can be retried or repaired.

The persisted onboarding record should contain:

- Current step.
- Completed steps.
- Last failure code and safe diagnostic message.
- Business package ID and package configuration version.
- First branch ID.
- Last readiness-check timestamp.

### 4.3 API response

Company creation should return an explicit provisioning response rather than making the frontend infer readiness from a `Company` object:

```json
{
  "companyId": 123,
  "branchId": 456,
  "businessPackageId": "car_workshop",
  "status": "awaiting_payment",
  "currentStep": "billing",
  "blockingReason": "branch_subscription_not_active",
  "nextAction": "open_billing"
}
```

Do not return secrets, raw SQL errors, or internal schema names.

## 5. Implementation phases

### Phase 1: Flyway configuration pack

All database and reference-data changes must use a new Flyway migration. Do not modify a migration that may already have been applied. The migration number must be the next free version after the current branch's accepted migration head; V214 and V215 must be coordinated before choosing it.

#### 5.1 Workshop company template

Add a `workshop_retail_service` company template using existing module keys and settings:

- POS enabled.
- Inventory enabled.
- Clients enabled.
- Finance enabled.
- Branch-active requirement enabled.
- Shift tracking enabled.
- Appointment/service flow enabled where supported.

Update `car_workshop.default_template_id` to this template and increment its configuration version.

This template supplies operational defaults only. The effective-configuration resolver must still allow the commercial plan to disable non-entitled capabilities.

#### 5.2 Inventory business lines and templates

Add the `AUTO` inventory business line and these templates:

| Template | Item intent | Inventory tracking |
| --- | --- | --- |
| `auto_part` | Replacement or repair part | Yes |
| `auto_consumable` | Oil, coolant, fluid, cleaner, or workshop supply | Yes |
| `auto_accessory` | Interior, exterior, electronic, or safety accessory | Yes |
| `mobile_spare_part` | Screen, battery, port, camera, or other phone repair part | Yes |

Reuse the existing dynamic attribute tables. Seed appropriate definitions such as:

- Brand/manufacturer.
- Manufacturer part number.
- Barcode/GTIN when available.
- OEM/reference number.
- Condition.
- Warranty.
- Compatible make, model, year, and engine for automotive templates.
- Compatible device brand and model for mobile spare parts.
- Pack size or unit details for consumables.

The migration must update public metadata and synchronize it idempotently into every existing tenant schema. New-tenant provisioning must continue copying the same public source metadata.

#### 5.3 Package taxonomy version

Increment package configuration versions and seed stable category keys. Avoid display-label keys so labels can be translated or renamed without breaking product associations.

### Phase 2: Canonical package-derived branch provisioning

#### 5.4 Resolve the package once

At company creation:

1. Validate `businessPackageId` against the active public catalog.
2. Resolve the package, company template, inventory business line, and onboarding label.
3. Pass a canonical provisioning context through tenant and branch creation.

Do not trust the frontend `branchMajor` for a tenant that already has an assigned package.

#### 5.5 First branch

Replace the mobile-default overload behavior for new package-aware onboarding:

- `mobile_shop` creates a Mobile Shop branch.
- `car_workshop` creates a Car Workshop branch.
- Legacy tenants with no package retain a compatibility fallback.

Provision existing defaults in the same transaction:

- Branch tables.
- Finance accounts.
- Category snapshot.
- Tenant inventory metadata.
- Owner branch assignment.

#### 5.6 Additional branches

Additional branches inherit the tenant package. Remove the independent business-type choice from the normal frontend flow. The backend must derive the type even if an old client sends `Mobiles`.

Mixed business types inside one tenant are a separate product capability and are not part of this plan.

### Phase 3: Billing and onboarding completion

#### 5.7 First-branch subscription

Reuse the existing billing lifecycle:

- Ensure the first branch has a subscription/billing record.
- If an existing paid or granted entitlement is active, continue readiness immediately.
- Otherwise persist `awaiting_payment` and direct the owner to the current billing screen.
- Never set the branch active merely because schema provisioning succeeded.

After successful payment or entitlement activation, run readiness evaluation again. If every gate passes, set:

- Tenant status to `active`.
- Onboarding status to `completed`.
- Current step to `complete`.
- Completed steps to the full verified list.

#### 5.8 Failure and retry

- Keep provisioning idempotent.
- A failed transaction must not leave an apparently ready company.
- Retrying a successful step must not duplicate a branch, category snapshot, subscription, finance account, or template row.
- Use stable request identifiers for branch creation and extend equivalent protection to company onboarding if the current endpoint cannot safely replay a successful response.

### Phase 4: Shared categories across every consumer

#### 5.9 One taxonomy

Use the package taxonomy as the source for:

- POS category tiles.
- Inventory Add/Edit.
- Inventory Catalog filters.
- Product import validation.
- Category administration.

Each branch receives a schema-version-2 snapshot when it has no category configuration.

Add non-breaking metadata to the JSON snapshot:

```json
{
  "schemaVersion": 2,
  "source": {
    "packageId": "car_workshop",
    "packageConfigVersion": "v2",
    "seededAt": "2026-08-11T00:00:00Z"
  },
  "groups": []
}
```

Retain `categoryData` and `branchGroups` compatibility fields until all legacy consumers are removed.

#### 5.10 Safe customization rules

- Seed when missing.
- Never overwrite a customized branch during normal migration or startup.
- Administrative force-reseed must display that it replaces local configuration.
- Existing package reassignment must default to preserving branch categories.
- Version metadata must allow operators to identify outdated untouched snapshots.

#### 5.11 Workshop default taxonomy

Use a practical subset rather than copying an external taxonomy wholesale:

- Workshop services
  - Routine maintenance
  - Diagnostics
  - Engine and electrical repair
  - Brakes and suspension
  - Tire and wheel services
  - Air conditioning
  - Body and exterior work
- Replacement parts
  - Engine parts
  - Filters
  - Braking
  - Steering and suspension
  - Cooling
  - Electrical and lighting
  - Transmission and drivetrain
  - Exhaust
  - HVAC
  - Tires and wheels
  - Body, mirrors, and glass
- Fluids and consumables
  - Engine oil
  - Coolant
  - Brake and transmission fluids
  - Cleaners and additives
  - Workshop supplies
- Accessories
  - Interior
  - Exterior
  - Electronics
  - Safety

#### 5.12 Mobile Shop taxonomy

Preserve existing groups and complete coverage for:

- Phones, tablets, and wearables.
- Chargers, cables, power banks, cases, protectors, and audio.
- Screens, batteries, charging ports, cameras, and internal spare parts.
- Hardware repair, software service, and diagnostics.

#### 5.13 Product injection cleanup

For version-2 taxonomy payloads, product membership must come from persisted product/category data. Do not rely on read-time injection using mobile-specific mappings. Keep the legacy injection path only where required for older payloads and add deprecation coverage.

### Phase 5: Product readiness without fabricated inventory

#### 5.14 Product template resolution

Create one backend resolver mapping package identity to inventory business line:

- `mobile_shop` or `retail_mobile` -> `MOBILE`.
- `car_workshop` or `workshop_service` -> `AUTO`.

Expose the resolved business-line key in the package response so the frontend does not reproduce package mapping rules independently.

#### 5.15 Add Inventory Item

- Filter templates by the resolved company business line.
- Select `auto_part` as the default workshop template.
- Select `mobile_device` as the default Mobile Shop template.
- Allow the user to choose accessory, spare-part, or consumable alternatives.
- Continue using the existing generic catalog and pricing models.

#### 5.16 Bulk product import

Replace hardcoded `MOBILE/mobile_device` defaults with package-derived defaults in both template generation and confirmation.

For an empty company, the existing CSV download should include package-specific representative rows. The following fields must remain for the merchant to confirm:

- Real product name.
- Manufacturer and MPN where assigned.
- Barcode/GTIN where assigned.
- Supplier-specific SKU.
- Purchase and selling prices.
- Opening quantity.
- Actual compatibility data.

Do not automatically create active products with guessed prices, stock, MPNs, or vehicle compatibility. Such data would contaminate inventory valuation, availability, and customer sales.

#### 5.17 Immediate service sales

Reuse POS quick items for labor, inspection, diagnostics, and custom service charges. Quick services remain non-stock and sellable. Stocked parts and consumables use the normal inventory receipt and POS flow.

### Phase 6: Repair-area reuse

Use backward-compatible aliases and package-aware labels instead of a new work-order module:

| Existing field | Mobile label | Workshop label |
| --- | --- | --- |
| `phoneName` | Device | Vehicle make/model |
| `imei` | IMEI | Plate or VIN |
| `deviceCondition` | Device condition | Vehicle condition |
| `accessories` | Accessories received | Items received with vehicle |
| `problem` | Reported problem | Reported complaint |
| `usedParts` | Repair parts | Workshop parts and consumables |

The backend should accept generic aliases while retaining legacy JSON names for current mobile clients. The frontend chooses labels from the assigned package. Existing client, fee, status, parts-consumption, and checkout behavior remains unchanged.

This reuse is sufficient for a basic job intake. A normalized vehicle register, separate VIN and plate fields, mileage history, service schedules, external parts-fitment database, labor estimator, and VIN decoder are out of scope and require a separate approved feature plan.

### Phase 7: Frontend onboarding and routing

#### 5.18 Company creation review

Display:

- Selected business package.
- Commercial plan.
- Effective company template summary.
- Default category groups.
- Inventory template summary.
- Which capabilities are unavailable on the selected plan.

#### 5.19 Post-creation behavior

Follow the backend response:

- `ready`: direct to login or the operational application as allowed by the authentication flow.
- `awaiting_payment`: direct to the existing billing workflow.
- `failed`: show a retryable message and support reference.

Do not always redirect to login without explaining whether provisioning succeeded.

#### 5.20 Existing screens

- Add Branch shows inherited business type as read-only.
- Add Inventory Item supports `AUTO` and `mobile_spare_part` templates.
- Category management consumes package/version metadata.
- Product import shows the effective package defaults.
- POS continues using backend taxonomy; only translations, visual labels, and tests should change.
- Fix Area uses mobile or workshop terminology based on the assigned package.

## 6. Existing-tenant remediation

Run a read-only audit before any backfill. Report at least:

- Tenant and business package.
- Company template and explicit overrides.
- Branch IDs and branch major values.
- Category snapshot presence, package source, and version.
- Required inventory template presence.
- Tenant/onboarding state.
- First-branch billing state.
- Owner role and branch assignment.

Backfill only safe cases:

- `car_workshop` tenant still using the automatically assigned `service_office` template.
- Workshop branch with legacy `Mobiles` major and no evidence of intentional mixed configuration.
- Empty branch category configuration.
- Missing public-to-tenant inventory template metadata.
- Incomplete onboarding whose readiness checks now pass.

Do not overwrite:

- Customized branch categories.
- Explicit tenant template overrides.
- Deliberate business-package reassignments.
- Billing or payment status.
- Existing product identifiers, stock, or prices.

Where a tenant is system-ready but unpaid, create or repair the normal pending billing workflow; never backfill it as paid through a migration.

## 7. Verification strategy

### 7.1 Flyway tests

- Replay from an empty PostgreSQL database through the latest migration.
- Upgrade from the current production-compatible migration head.
- Verify migrations are idempotent where they iterate tenant schemas.
- Verify template/category reference data has stable keys and no duplicates.
- Verify existing customized tenant data is preserved.

### 7.2 Backend tests

- Business-package resolution and legacy fallback.
- First-branch major for Mobile Shop and Car Workshop.
- Additional-branch package inheritance.
- Tenant template selection.
- Category snapshot structure and provenance.
- Inventory template synchronization.
- Product import package defaults.
- First-branch billing provisioning.
- Readiness state transitions.
- Retry after partial failure.
- Replay after success without duplicates.
- Transaction rollback when a required gate fails.
- Owner company and branch authorization.

### 7.3 Frontend tests

- Company onboarding sends the package ID and presents correct review details.
- Add Branch does not allow a conflicting type.
- Mobile package resolves to `MOBILE` templates.
- Workshop package resolves to `AUTO` templates.
- Workshop never falls back to `mobile_device`.
- POS uses taxonomy groups for both packages.
- Inventory and import use the same category source.
- Readiness routing handles ready, awaiting-payment, and failed states.
- Repair labels switch without changing the legacy data contract.

### 7.4 End-to-end matrix

Exercise at least:

| Package | Plan | Expected result |
| --- | --- | --- |
| Mobile Shop | Starter | Basic POS, catalog, categories, clients; no supplier management |
| Mobile Shop | Pro | Full entitled inventory and supplier workflow |
| Car Workshop | Starter | Basic POS, workshop categories, parts catalog, clients; no supplier management |
| Car Workshop | Pro | Full entitled workshop inventory, supplier, service, and finance workflow |

For every case, verify unpaid and paid onboarding paths.

## 8. Definition of done

The implementation is complete when a newly created paid Car Workshop company can:

1. Log in as the owner.
2. Enter its correctly typed first branch.
3. See workshop categories in POS, inventory, and import.
4. Add or import a real automotive part using an automotive template.
5. Receive stock with a real price and quantity.
6. Sell the part through the existing POS.
7. Sell a custom labor/service quick item.
8. Open a workshop intake using automotive terminology and consume parts.
9. Remain within the selected commercial-plan entitlements.
10. Show tenant status `active` and onboarding status `completed`.

The equivalent Mobile Shop path must continue working and must additionally support a proper mobile spare-parts template.

## 9. Non-goals

- A separate automotive POS.
- One-off code forks per tenant.
- A complete external automotive taxonomy import.
- Automatic creation of fake sellable stock.
- VIN decoding or registration lookup.
- Full vehicle history and fleet management.
- External supplier catalog synchronization.
- Automatic year/make/model fitment search.
- Workshop labor estimation or technician scheduling beyond existing capabilities.
- Mixed business packages per branch inside one tenant.

## 10. Delivery order

Implement in this dependency order:

1. Flyway company template, business line, templates, attributes, and taxonomy version.
2. Canonical package resolution and package-derived branch creation.
3. First-branch billing provisioning and readiness evaluator.
4. Onboarding completion and response contract.
5. Shared category behavior and version/provenance handling.
6. Package-derived inventory and import defaults.
7. Frontend routing and package-aware existing screens.
8. Repair-area compatibility labels and aliases.
9. Existing-tenant audit and controlled backfill.
10. Full PostgreSQL, backend, frontend, and end-to-end verification.

Do not begin production backfill until the new-company matrix passes for both packages and the read-only audit has been reviewed.

## 11. External design references

- [AWS SaaS Lens: General design principles](https://docs.aws.amazon.com/wellarchitected/latest/saas-lens/general-design-principles.html) recommends a single automated and repeatable tenant-onboarding process.
- [AWS SaaS Lens: Operate](https://docs.aws.amazon.com/wellarchitected/latest/saas-lens/operate.html) treats identity, tenant state, billing integration, and provisioning as coordinated onboarding responsibilities before activation.
- [Redgate Flyway: Versioned migrations](https://documentation.red-gate.com/flyway/flyway-concepts/migrations/versioned-migrations) recommends fix-forward versioned migrations for schema and reference-data changes rather than modifying applied scripts.
- [Shopify Standard Product Taxonomy](https://github.com/Shopify/product-taxonomy) provides stable taxonomy structures and a Vehicles & Parts reference that can inform the smaller operational taxonomy.
- [Google Merchant Center MPN guidance](https://support.google.com/merchants/answer/6324482?hl=en-GB) explains manufacturer part-number identity and warns against inventing an MPN.
