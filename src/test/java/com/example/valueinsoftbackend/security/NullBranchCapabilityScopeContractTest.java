package com.example.valueinsoftbackend.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract: a capability check that passes a null branch must name a company- or self-scoped capability.
 *
 * <p><b>Why this exists.</b> {@code AuthenticatedEffectiveConfigurationService.resolveTenantContext}
 * does not treat a null branch as "company-wide". It falls back to the caller's <em>own</em>
 * branch:
 *
 * <pre>
 *   Integer activeBranchId = requestedBranchId;
 *   if (activeBranchId == null &amp;&amp; user.getBranchId() &gt; 0) {
 *       activeBranchId = user.getBranchId();
 *   }
 * </pre>
 *
 * <p>So {@code assertAuthenticatedCapability(name, companyId, null, cap)} authorizes against the
 * caller's branch. That is harmless when {@code cap} is declared {@code scope_type = 'company'} —
 * grants are company-wide, so the resolved branch changes nothing. Self-scoped capabilities
 * likewise do not grant access to another branch; their resources belong to the caller. It is a cross-branch hole when
 * {@code cap} is declared {@code 'branch'}: the caller passes the check on their own branch's grant
 * while the statement underneath acts on whatever id they supplied.
 *
 * <p>That is exactly how the fix-area repair endpoints became reachable across branches —
 * {@code pos.repair.edit} is branch-scoped and granted to {@code Cashier} by default. See §0g of
 * BACKEND_TEST_COVERAGE_PLAN.md.
 *
 * <p><b>What this test does and does not see.</b> It reads the sources directly (the same approach
 * as {@code RuntimeDdlRetirementTest}) and matches the literal shape
 * {@code assertAuthenticatedCapability(…, …, null, "capability.key")}. It therefore does <em>not</em>
 * catch:
 *
 * <ul>
 *   <li>calls routed through a local helper that passes the null on
 *       ({@code PayrollController.authorize}, {@code InventoryWorkspaceController.authorize});</li>
 *   <li>a branch computed as a ternary, such as {@code bid > 0 ? bid : null};</li>
 *   <li>a capability supplied as a constant or variable rather than a literal.</li>
 * </ul>
 *
 * <p>Those are worth closing eventually, but the literal form is the common one and is what the
 * confirmed bug looked like. A partial guard that runs on every build beats a complete audit that
 * happens once.
 *
 * <p><b>A known gap in the rule itself.</b> {@code platform_capabilities.scope_type} and
 * {@code role_grants.scope_type} are separate columns and can disagree — {@code V18} grants
 * {@code BranchManager} the company-declared {@code company.settings.read} at {@code 'branch'}
 * scope. This test only reads the capability declaration, so it would not flag a company-declared
 * capability that is granted at branch scope somewhere and then checked with a null branch.
 * Nothing is currently exposed that way, but the strictly better invariant is to join
 * {@code role_grants} too and flag any capability granted at branch scope anywhere. Same query
 * shape, worth doing when someone next touches this.
 */
class NullBranchCapabilityScopeContractTest {

    private static final Path SOURCE_ROOT = Path.of("src", "main", "java");
    private static final Path MIGRATION_ROOT = Path.of("src", "main", "resources", "db", "migration");

    /**
     * A capability check with a null branch and a literal capability key, tolerant of line breaks
     * between the arguments. The first two arguments are matched loosely because they vary
     * (principal.getName(), an actor record, a bare name) but never contain a semicolon.
     */
    private static final Pattern NULL_BRANCH_CALL = Pattern.compile(
            "assertAuthenticatedCapability\\s*\\(\\s*[^;{}]*?,\\s*[^;{}]*?,\\s*null\\s*,\\s*\"([a-zA-Z0-9_.]+)\"\\s*\\)",
            Pattern.DOTALL);

    /** platform_capabilities rows: (key, module, resource, action, scope_type, status, description). */
    private static final Pattern CAPABILITY_ROW = Pattern.compile(
            "\\(\\s*'([a-zA-Z0-9_.]+)'\\s*,\\s*'[^']*'\\s*,\\s*'[^']*'\\s*,\\s*'[^']*'\\s*,\\s*'(company|branch|platform|global|self)'",
            Pattern.CASE_INSENSITIVE);

    /**
     * Known violations, kept green so the build stays usable while they are scheduled. Every entry
     * is a live cross-branch exposure — remove the entry when the call site is fixed, never add one
     * to silence a new failure.
     *
     * <p>{@code pos.repair.edit}: fix-area markSlotPaidAndSave / reverseRepairPayment / closeSlot.
     * Branch-scoped and granted to Cashier, so a cashier can settle, reverse or close another
     * branch's ticket; closeSlot also deletes its parts rows.
     */
    private static final Set<String> ACCEPTED_VIOLATIONS = Set.of("pos.repair.edit");

    @Test
    void everyCapabilityCheckedWithANullBranchIsDeclaredCompanyOrSelfScoped() throws IOException {
        Map<String, String> scopeByCapability = readDeclaredCapabilityScopes();
        List<String> offenders = new ArrayList<>();

        for (Map.Entry<Path, Set<String>> entry : readNullBranchCapabilitiesBySource().entrySet()) {
            for (String capability : entry.getValue()) {
                String scope = scopeByCapability.get(capability);
                if (scope == null) {
                    // An unseeded capability cannot be reasoned about; flag it rather than assume.
                    offenders.add(capability + " (no platform_capabilities row) at " + entry.getKey());
                } else if (!"company".equalsIgnoreCase(scope) && !"self".equalsIgnoreCase(scope)
                        && !ACCEPTED_VIOLATIONS.contains(capability)) {
                    offenders.add(capability + " (declared '" + scope + "') at " + entry.getKey());
                }
            }
        }

        assertTrue(offenders.isEmpty(),
                "A null branch authorizes against the caller's OWN branch, so these branch-scoped "
                        + "capabilities are checked in the wrong scope. Either pass the real branch, "
                        + "derive it from the entity, or use an appropriate company/self-scoped capability:\n  "
                        + String.join("\n  ", offenders));
    }

    @Test
    void theAcceptedViolationListDoesNotOutliveItsEntries() throws IOException {
        // A ratchet is only useful if it tightens. If a listed capability no longer appears with a
        // null branch, the fix landed and the entry must go — otherwise the list quietly becomes a
        // permanent exemption.
        Set<String> stillPresent = new LinkedHashSet<>();
        readNullBranchCapabilitiesBySource().values().forEach(stillPresent::addAll);

        List<String> stale = ACCEPTED_VIOLATIONS.stream()
                .filter(capability -> !stillPresent.contains(capability))
                .toList();

        assertTrue(stale.isEmpty(),
                "These capabilities are no longer checked with a null branch — remove them from "
                        + "ACCEPTED_VIOLATIONS: " + stale);
    }

    @Test
    void theCapabilitySeedIsParsedRatherThanSilentlyEmpty() throws IOException {
        // Without this, a change to the migration format would make the contract test pass by
        // finding nothing to check — the worst way for a guard to fail.
        Map<String, String> scopes = readDeclaredCapabilityScopes();

        assertTrue(scopes.size() > 50,
                "expected the capability seed to yield many rows, parsed " + scopes.size());
        assertEquals("self", scopes.get("profile.self.performance"));
        assertEquals("self", scopes.get("notification.feed.read.self"));
        assertEquals("branch", scopes.get("pos.repair.edit"));
        assertEquals("company", scopes.get("payroll.run.approve"));
        assertEquals("company", scopes.get("clients.account.archive"));
    }

    @Test
    void theSourceScannerFindsCallSitesRatherThanSilentlyMatchingNothing() throws IOException {
        Map<Path, Set<String>> found = readNullBranchCapabilitiesBySource();

        assertTrue(found.values().stream().mapToInt(Set::size).sum() > 0,
                "the scanner matched no null-branch capability checks at all, which almost "
                        + "certainly means the pattern no longer matches the source");
    }

    // ---------------------------------------------------------------------
    // Scanning
    // ---------------------------------------------------------------------

    private Map<Path, Set<String>> readNullBranchCapabilitiesBySource() throws IOException {
        Map<Path, Set<String>> byFile = new HashMap<>();
        try (Stream<Path> sources = Files.walk(SOURCE_ROOT)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                String content = Files.readString(source);
                if (!content.contains("assertAuthenticatedCapability")) {
                    continue;
                }
                Matcher matcher = NULL_BRANCH_CALL.matcher(content);
                Set<String> capabilities = new LinkedHashSet<>();
                while (matcher.find()) {
                    capabilities.add(matcher.group(1));
                }
                if (!capabilities.isEmpty()) {
                    byFile.put(source, capabilities);
                }
            }
        }
        return byFile;
    }

    private Map<String, String> readDeclaredCapabilityScopes() throws IOException {
        Map<String, String> scopes = new HashMap<>();
        try (Stream<Path> migrations = Files.walk(MIGRATION_ROOT)) {
            for (Path migration : migrations.filter(path -> path.toString().endsWith(".sql")).sorted().toList()) {
                String content = Files.readString(migration);
                if (!content.contains("platform_capabilities")) {
                    continue;
                }
                Matcher matcher = CAPABILITY_ROW.matcher(content);
                while (matcher.find()) {
                    // Later migrations may redefine a capability; last write wins, matching the
                    // ON CONFLICT DO UPDATE semantics the seeds use.
                    scopes.put(matcher.group(1), matcher.group(2).toLowerCase());
                }
            }
        }
        return scopes;
    }
}
