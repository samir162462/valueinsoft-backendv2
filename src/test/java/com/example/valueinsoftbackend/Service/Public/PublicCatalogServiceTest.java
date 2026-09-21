package com.example.valueinsoftbackend.Service.Public;

import com.example.valueinsoftbackend.DatabaseRequests.Public.DbPublicCatalog;
import com.example.valueinsoftbackend.Model.Public.PublicProductDTO;
import com.example.valueinsoftbackend.Model.Public.PublicTenantDTO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The anonymous storefront catalogue.
 *
 * <p>Thin by design — most methods are one line — but it is the only service in the codebase
 * reached without authentication, so the one piece of logic it does have is the tenant boundary
 * and that is what these tests pin.
 *
 * <p>The shape is: a caller supplies a {@code tenantCode}, the service resolves it to a
 * {@code tenantId}, and every subsequent query is scoped to the resolved id. An unresolvable code
 * returns empty rather than querying with a null id. That is the whole isolation story for
 * anonymous traffic, and "return empty instead of calling the repository" is exactly the kind of
 * guard that reads as redundant to someone tidying up.
 *
 * <p>Checked while writing these, and recorded so it is not re-investigated: the two methods that
 * take a raw {@code tenantId} rather than a code — {@code getTenantInfoById} and
 * {@code updateTenantInfo} — are not reachable anonymously. {@code PublicCatalogController} exposes
 * only the four code-scoped reads; the id-based pair lives behind
 * {@code AdminPublicCatalogController}, which asserts {@code company.settings.read} and
 * {@code company.settings.edit} respectively.
 */
class PublicCatalogServiceTest {

    private static final String TENANT_CODE = "acme-mobiles";
    private static final int TENANT_ID = 1074;

    private DbPublicCatalog dbPublicCatalog;
    private PublicCatalogService service;

    @BeforeEach
    void setUp() {
        dbPublicCatalog = Mockito.mock(DbPublicCatalog.class);
        service = new PublicCatalogService(dbPublicCatalog);
    }

    // ---------------------------------------------------------------------
    // The tenant boundary
    // ---------------------------------------------------------------------

    @Test
    void productsAreScopedToTheResolvedTenantRatherThanToTheSuppliedCode() {
        // The code is resolved once and the id is what reaches the query, so a caller cannot
        // supply a tenant id directly on this path.
        List<PublicProductDTO> products = List.of(new PublicProductDTO());
        when(dbPublicCatalog.resolveTenantIdByCode(TENANT_CODE)).thenReturn(TENANT_ID);
        when(dbPublicCatalog.getPublicProducts(TENANT_ID, "phones", "pixel")).thenReturn(products);

        assertSame(products, service.getProducts(TENANT_CODE, "phones", "pixel"));

        verify(dbPublicCatalog).getPublicProducts(TENANT_ID, "phones", "pixel");
    }

    @Test
    void anUnknownTenantCodeYieldsNoProductsAndNoQuery() {
        // Failing closed matters more here than anywhere else in the codebase: this path has no
        // authenticated principal behind it. Passing a null tenant id to the query instead would
        // be one deleted line away.
        when(dbPublicCatalog.resolveTenantIdByCode("does-not-exist")).thenReturn(null);

        assertTrue(service.getProducts("does-not-exist", null, null).isEmpty());

        verify(dbPublicCatalog, never()).getPublicProducts(anyInt(), nullable(String.class),
                nullable(String.class));
    }

    @Test
    void anUnknownTenantCodeYieldsNoSingleProductAndNoQuery() {
        when(dbPublicCatalog.resolveTenantIdByCode("does-not-exist")).thenReturn(null);

        assertNull(service.getProduct("does-not-exist", 31));

        verify(dbPublicCatalog, never()).getPublicProductById(anyInt(), anyInt());
    }

    @Test
    void anUnknownTenantCodeYieldsNoCategoriesAndNoQuery() {
        when(dbPublicCatalog.resolveTenantIdByCode("does-not-exist")).thenReturn(null);

        assertTrue(service.getCategories("does-not-exist").isEmpty());

        verify(dbPublicCatalog, never()).getPublicCategories(anyInt());
    }

    @Test
    void aProductIdIsAlwaysPairedWithTheResolvedTenant() {
        // A product id from another tenant's catalogue is not rejected here — it is simply looked
        // up within the resolved tenant, so it finds nothing. Scoping the query rather than
        // validating the id is the stronger position, and this pins that the pair is always
        // (resolved tenant, requested product) and never the product id alone.
        PublicProductDTO product = new PublicProductDTO();
        when(dbPublicCatalog.resolveTenantIdByCode(TENANT_CODE)).thenReturn(TENANT_ID);
        when(dbPublicCatalog.getPublicProductById(TENANT_ID, 31)).thenReturn(product);

        assertSame(product, service.getProduct(TENANT_CODE, 31));

        verify(dbPublicCatalog).getPublicProductById(TENANT_ID, 31);
    }

    @Test
    void categoriesAreScopedToTheResolvedTenant() {
        List<String> categories = List.of("phones", "accessories");
        when(dbPublicCatalog.resolveTenantIdByCode(TENANT_CODE)).thenReturn(TENANT_ID);
        when(dbPublicCatalog.getPublicCategories(TENANT_ID)).thenReturn(categories);

        assertSame(categories, service.getCategories(TENANT_CODE));

        verify(dbPublicCatalog).getPublicCategories(TENANT_ID);
    }

    @Test
    void absentFiltersAreForwardedAsNullForTheQueryToIgnore() {
        // category and search are both optional request parameters; the service does not
        // substitute empty strings, which would turn "no filter" into "match the empty string".
        when(dbPublicCatalog.resolveTenantIdByCode(TENANT_CODE)).thenReturn(TENANT_ID);
        when(dbPublicCatalog.getPublicProducts(anyInt(), nullable(String.class), nullable(String.class)))
                .thenReturn(List.of());

        service.getProducts(TENANT_CODE, null, null);

        verify(dbPublicCatalog).getPublicProducts(TENANT_ID, null, null);
    }

    // ---------------------------------------------------------------------
    // Direct-by-code and by-id lookups
    // ---------------------------------------------------------------------

    @Test
    void tenantInfoByCodeIsLookedUpDirectlyWithoutResolvingAnId() {
        // Unlike the three above, this one has no second query to scope — the code itself is the
        // lookup key, so there is nothing to resolve first.
        PublicTenantDTO tenant = new PublicTenantDTO();
        when(dbPublicCatalog.getPublicTenantByCode(TENANT_CODE)).thenReturn(tenant);

        assertSame(tenant, service.getTenantInfo(TENANT_CODE));

        verify(dbPublicCatalog, never()).resolveTenantIdByCode(anyString());
    }

    @Test
    void anUnknownTenantCodeReturnsNullSoTheControllerCanAnswerNotFound() {
        when(dbPublicCatalog.getPublicTenantByCode("does-not-exist")).thenReturn(null);

        assertNull(service.getTenantInfo("does-not-exist"));
    }

    @Test
    void theAdminLookupAndWriteTakeATenantIdDirectly() {
        // Both are admin-only (see the class comment). They accept an id rather than a code
        // because the authenticated caller's company is already known, and the controller asserts
        // a capability against exactly that id before calling in.
        PublicTenantDTO tenant = new PublicTenantDTO();
        PublicTenantDTO update = new PublicTenantDTO();
        when(dbPublicCatalog.getPublicTenantById(TENANT_ID)).thenReturn(tenant);

        assertSame(tenant, service.getTenantInfoById(TENANT_ID));
        service.updateTenantInfo(TENANT_ID, update);

        verify(dbPublicCatalog).upsertPublicTenant(TENANT_ID, update);
    }

    @Test
    void theWriteIsAnUpsertRatherThanAnUpdateSoFirstTimeSetupWorks() {
        // A tenant that has never configured a storefront has no row; an update would silently
        // affect nothing and the settings screen would appear to save while changing nothing.
        PublicTenantDTO dto = new PublicTenantDTO();

        service.updateTenantInfo(TENANT_ID, dto);

        verify(dbPublicCatalog).upsertPublicTenant(TENANT_ID, dto);
        verify(dbPublicCatalog, never()).getPublicTenantById(anyInt());
    }

}
