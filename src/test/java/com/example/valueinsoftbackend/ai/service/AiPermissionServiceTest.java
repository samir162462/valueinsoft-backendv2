package com.example.valueinsoftbackend.ai.service;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.ai.config.AiProperties;
import com.example.valueinsoftbackend.ai.memory.AiConversationRecord;
import com.example.valueinsoftbackend.ai.memory.AiConversationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The authorization surface for the AI assistant, which can read sales, inventory, clients,
 * suppliers and shift data on a user's behalf. Everything it is allowed to see is decided
 * here.
 *
 * Authorization code fails in a direction that keeps working: a check that wrongly returns
 * "allowed" produces no error, no log line and no failing test — the feature simply works for
 * more people than intended. So these tests assert denial at least as carefully as they
 * assert access.
 */
class AiPermissionServiceTest {

    private static final long COMPANY_ID = 11L;
    private static final long USER_ID = 501L;
    private static final String USERNAME = "cashier.one";

    private AiProperties aiProperties;
    private AiSecurityContextResolver securityContextResolver;
    private AiConversationRepository conversationRepository;
    private AuthorizationService authorizationService;
    private AiPermissionService service;

    @BeforeEach
    void setUp() {
        aiProperties = mock(AiProperties.class);
        securityContextResolver = mock(AiSecurityContextResolver.class);
        conversationRepository = mock(AiConversationRepository.class);
        authorizationService = mock(AuthorizationService.class);
        service = new AiPermissionService(
                aiProperties, securityContextResolver, conversationRepository, authorizationService);

        when(aiProperties.isEnabled()).thenReturn(true);
        when(aiProperties.isToolsEnabled()).thenReturn(true);
    }

    private AiSecurityContext context(String role) {
        return new AiSecurityContext(COMPANY_ID, USER_ID, USERNAME, role, 7L, Set.of(7L));
    }

    private void grant(String capability) {
        when(authorizationService.hasAuthenticatedCapability(
                eq(USERNAME), eq((int) COMPANY_ID), any(), eq(capability))).thenReturn(true);
    }

    private String codeOf(org.junit.jupiter.api.function.Executable action) {
        return assertThrows(ApiException.class, action).getCode();
    }

    // ── Global kill switches ──────────────────────────────────────────────────────────

    @Test
    void refusesEverythingWhenAiIsDisabled() {
        when(aiProperties.isEnabled()).thenReturn(false);
        assertEquals("AI_DISABLED", codeOf(() -> service.validateAiEnabled()));
    }

    @Test
    void allowsRequestsWhenAiIsEnabled() {
        assertDoesNotThrow(() -> service.validateAiEnabled());
    }

    @Test
    void theToolsKillSwitchBlocksEveryModeExceptHelp() {
        when(aiProperties.isToolsEnabled()).thenReturn(false);

        assertEquals("AI_TOOLS_DISABLED",
                codeOf(() -> service.validateModeAccess(context("CASHIER"), AiMode.SALES)));
    }

    @Test
    void theToolsKillSwitchAlsoBlocksAdminMode() {
        when(aiProperties.isToolsEnabled()).thenReturn(false);

        // Checked before the admin branch, so an owner cannot route around the switch.
        assertEquals("AI_TOOLS_DISABLED",
                codeOf(() -> service.validateModeAccess(context("OWNER"), AiMode.ADMIN)));
    }

    @Test
    void helpModeBypassesTheToolsSwitchAndEveryCapabilityCheck() {
        when(aiProperties.isToolsEnabled()).thenReturn(false);

        // HELP answers questions about the product itself and reads no tenant data, so it
        // returns before any capability is consulted.
        assertDoesNotThrow(() -> service.validateModeAccess(context(null), AiMode.HELP));
        verify(authorizationService, never())
                .hasAuthenticatedCapability(anyString(), any(), any(), anyString());
    }

    // ── Mode access ───────────────────────────────────────────────────────────────────

    @Test
    void grantsAModeWhenTheUserHoldsAnyOneOfItsCapabilities() {
        // BUSINESS accepts seven different capabilities; holding the last one is enough.
        grant("pos.shift.read");

        assertDoesNotThrow(() -> service.validateModeAccess(context("CASHIER"), AiMode.BUSINESS));
    }

    @Test
    void deniesAModeWhenTheUserHoldsNoneOfItsCapabilities() {
        assertEquals("AI_MODE_ACCESS_DENIED",
                codeOf(() -> service.validateModeAccess(context("CASHIER"), AiMode.INVENTORY)));
    }

    @Test
    void doesNotAcceptACapabilityFromADifferentMode() {
        // Inventory access must not unlock supplier data.
        grant("inventory.item.read");

        assertEquals("AI_MODE_ACCESS_DENIED",
                codeOf(() -> service.validateModeAccess(context("CASHIER"), AiMode.SUPPLIERS)));
    }

    // ── Admin access: role OR capability ──────────────────────────────────────────────

    @Test
    void grantsAdminToTheOwnerRole() {
        assertDoesNotThrow(() -> service.validateAdminAccess(context("OWNER")));
    }

    @Test
    void grantsAdminRegardlessOfRoleCasingOrPadding() {
        // Roles arrive from a stored column, so casing is not guaranteed.
        assertDoesNotThrow(() -> service.validateAdminAccess(context("  owner  ")));
        assertDoesNotThrow(() -> service.validateAdminAccess(context("SupportAdmin")));
    }

    @Test
    void grantsAdminOnTheCapabilityAloneWithoutAnAdminRole() {
        grant("platform.admin.read");

        assertDoesNotThrow(() -> service.validateAdminAccess(context("CASHIER")));
    }

    @Test
    void deniesAdminToAnOrdinaryRoleWithoutTheCapability() {
        assertEquals("AI_ADMIN_ACCESS_DENIED",
                codeOf(() -> service.validateAdminAccess(context("CASHIER"))));
    }

    @Test
    void deniesAdminWhenTheRoleIsAbsent() {
        // A null role must not normalize into something that matches an admin entry.
        assertEquals("AI_ADMIN_ACCESS_DENIED",
                codeOf(() -> service.validateAdminAccess(context(null))));
    }

    @Test
    void doesNotTreatARoleThatMerelyContainsAdminAsAdmin() {
        // Membership is exact-match on the set, not a substring test.
        assertEquals("AI_ADMIN_ACCESS_DENIED",
                codeOf(() -> service.validateAdminAccess(context("ADMINISTRATIVE_ASSISTANT"))));
    }

    // ── Conversation isolation ────────────────────────────────────────────────────────

    @Test
    void deniesAConversationBelongingToAnotherCompany() {
        AiConversationRecord otherTenant = conversation(999L, USER_ID, null);

        assertEquals("CONVERSATION_ACCESS_DENIED",
                codeOf(() -> service.validateConversationAccess(otherTenant, context("OWNER"))));
    }

    @Test
    void deniesAConversationBelongingToAnotherUserInTheSameCompany() {
        // Same tenant is not enough — AI conversations can contain anything the other user
        // asked about, so they are private per user.
        AiConversationRecord otherUser = conversation(COMPANY_ID, 999L, null);

        assertEquals("CONVERSATION_ACCESS_DENIED",
                codeOf(() -> service.validateConversationAccess(otherUser, context("OWNER"))));
    }

    @Test
    void allowsAUsersOwnConversation() {
        assertDoesNotThrow(() ->
                service.validateConversationAccess(conversation(COMPANY_ID, USER_ID, null), context("CASHIER")));
    }

    @Test
    void revalidatesTheBranchOfABranchScopedConversation() {
        service.validateConversationAccess(conversation(COMPANY_ID, USER_ID, 7L), context("CASHIER"));

        // Branch membership can change after the conversation was created, so it is checked
        // on access rather than trusted from the record.
        verify(securityContextResolver).validateBranchAccess(any(), eq(7L));
    }

    @Test
    void skipsTheBranchCheckForACompanyWideConversation() {
        service.validateConversationAccess(conversation(COMPANY_ID, USER_ID, null), context("CASHIER"));

        verify(securityContextResolver, never()).validateBranchAccess(any(), any());
    }

    @Test
    void reportsAMissingConversationAsNotFound() {
        UUID id = UUID.randomUUID();
        when(conversationRepository.findActiveById(id)).thenReturn(Optional.empty());

        assertEquals("CONVERSATION_NOT_FOUND",
                codeOf(() -> service.validateConversationAccess(id, context("OWNER"))));
    }

    // ── Tool access ───────────────────────────────────────────────────────────────────

    @Test
    void deniesAnUnrecognisedToolByDefault() {
        // Deny-by-default: a tool nobody has mapped to a mode is refused rather than falling
        // through to an empty capability list, which would grant it to everyone.
        assertEquals("AI_TOOL_ACCESS_DENIED",
                codeOf(() -> service.validateToolAccess("payroll", context("OWNER"), 7L)));
    }

    @Test
    void requiresABranchForABranchScopedTool() {
        assertEquals("AI_BRANCH_REQUIRED",
                codeOf(() -> service.validateToolAccess("inventory", context("OWNER"), null)));
    }

    @Test
    void checksBranchAccessBeforeAnythingElse() {
        // The unknown tool is rejected, but only *after* the branch has been validated.
        assertThrows(ApiException.class,
                () -> service.validateToolAccess("unknown-tool", context("OWNER"), 7L));

        // Ordering matters: a caller must not learn which tools exist by probing a branch
        // they cannot see.
        verify(securityContextResolver).validateBranchAccess(any(), eq(7L));
    }

    @Test
    void mapsAToolNameToItsModeCaseInsensitively() {
        grant("inventory.item.read");

        assertDoesNotThrow(() -> service.validateToolAccess("  InventoryAiTools  ", context("CASHIER"), 7L));
    }

    // ── Secret masking ────────────────────────────────────────────────────────────────

    @Test
    void masksALongTokenLikeValue() {
        String masked = service.maskSensitiveData("token abcdefghijklmnopqrstuvwxyz012345");
        assertEquals("token [masked]", masked);
    }

    @Test
    void masksABearerPrefixAlongWithItsToken() {
        String masked = service.maskSensitiveData("Bearer abcdefghijklmnopqrstuvwxyz012345");
        assertEquals("[masked]", masked);
    }

    @Test
    void leavesShortValuesAlone() {
        // The threshold is 24 characters; ordinary words must survive so masking does not
        // destroy the text it is protecting.
        assertEquals("hello world", service.maskSensitiveData("hello world"));
    }

    @Test
    void toleratesNullAndBlankInput() {
        assertNull(service.maskSensitiveData(null));
        assertEquals("   ", service.maskSensitiveData("   "));
    }

    private AiConversationRecord conversation(long companyId, long userId, Long branchId) {
        return new AiConversationRecord(
                UUID.randomUUID(), companyId, branchId, userId, "BUSINESS", "Title",
                Instant.parse("2026-08-30T10:00:00Z"), Instant.parse("2026-08-30T10:00:00Z"), false);
    }
}
