package com.example.valueinsoftbackend.Service.product;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryImport.ProductImportRepository;
import com.example.valueinsoftbackend.Model.InventoryImport.ParsedProductImportRow;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportErrorResponse;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportMode;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportValidateResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductImportValidationServiceBoundedTest {

    @Test
    @SuppressWarnings("unchecked")
    void persistsOnlyBoundedChunksAndPreservesCrossChunkValidationSemantics() {
        ProductImportCsvParserService parser = mock(ProductImportCsvParserService.class);
        ProductImportRepository repository = mock(ProductImportRepository.class);
        ProductImportAuditService audit = mock(ProductImportAuditService.class);
        ProductImportFileStorageService files = mock(ProductImportFileStorageService.class);
        ProductImportErrorReportService errors = mock(ProductImportErrorReportService.class);
        ProductImportValidationService service = new ProductImportValidationService(
                parser, repository, audit, files, errors);
        MockMultipartFile file = new MockMultipartFile(
                "file", "products.csv", "text/csv",
                "product_name\nplaceholder\n".getBytes(StandardCharsets.UTF_8));

        when(repository.createBatch(eq(7), eq(11), eq(ProductImportMode.UPSERT),
                eq("products.csv"), any(), eq("owner"), any())).thenReturn(99L);
        when(repository.existingCategories(7, 11)).thenReturn(Set.of("PHONES"));
        when(repository.existingUnits(7)).thenReturn(Set.of("PCS"));
        when(repository.existingSuppliers(7, 11)).thenReturn(Set.of("ACME"));
        when(repository.existingProductsByBarcode(eq(7), any())).thenReturn(Map.of());
        when(repository.activeSerializedIdentifiers(eq(7), any())).thenReturn(Set.of());
        when(parser.parseInChunks(eq(file), eq(500), any())).thenAnswer(invocation -> {
            Consumer<List<ParsedProductImportRow>> consumer = invocation.getArgument(2);
            List<ParsedProductImportRow> rows = rows();
            consumer.accept(List.copyOf(rows.subList(0, 2)));
            consumer.accept(List.copyOf(rows.subList(2, 4)));
            return 4;
        });

        ProductImportValidateResponse response = service.validate(
                "owner", 7, 11, ProductImportMode.UPSERT,
                false, false, false, file);

        assertEquals(4, response.totalRows());
        assertEquals(0, response.validRows());
        assertEquals(2, response.warningRows());
        assertEquals(0, response.invalidRows());
        assertEquals(2, response.duplicateRows());
        verify(parser, times(2)).parseInChunks(eq(file), eq(500), any());
        verify(parser, never()).parse(file);

        ArgumentCaptor<List<ParsedProductImportRow>> persisted = ArgumentCaptor.forClass(List.class);
        verify(repository, times(2)).insertRows(eq(7), eq(11), eq(99L), persisted.capture());
        assertTrue(persisted.getAllValues().stream().allMatch(chunk -> chunk.size() <= 500));
        List<ParsedProductImportRow> stored = persisted.getAllValues().stream().flatMap(List::stream).toList();
        assertTrue(codes(stored.get(0)).contains("DUPLICATE_SKU_IN_FILE"));
        assertTrue(codes(stored.get(2)).contains("DUPLICATE_SKU_IN_FILE"));
        assertTrue(codes(stored.get(3)).contains("GROUP_VALUE_CONFLICT"));
        verify(repository).finalizeBatch(7, 99L, 4, 0, 2, 0, 2);
    }

    private List<ParsedProductImportRow> rows() {
        Map<String, String> standardOne = base("Standard one", "BAR-1");
        standardOne.put("sku", "DUP-SKU");
        Map<String, String> serializedOne = serialized("Serialized phone", "SERIAL-PHONE",
                "111111111111119", "100");
        Map<String, String> standardTwo = base("Standard two", "BAR-2");
        standardTwo.put("sku", "DUP-SKU");
        Map<String, String> serializedTwo = serialized("Serialized phone", "SERIAL-PHONE",
                "222222222222228", "101");
        return List.of(
                new ParsedProductImportRow(2, standardOne),
                new ParsedProductImportRow(3, serializedOne),
                new ParsedProductImportRow(4, standardTwo),
                new ParsedProductImportRow(5, serializedTwo));
    }

    private Map<String, String> serialized(String name, String barcode, String imei, String price) {
        Map<String, String> data = base(name, barcode);
        data.put("unit_code", "IMEI");
        data.put("imei", imei);
        data.put("supplier_name", "Acme");
        data.put("purchase_price", price);
        data.put("unit_cost", price);
        return data;
    }

    private Map<String, String> base(String name, String barcode) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("product_name", name);
        data.put("barcode", barcode);
        data.put("category", "Phones");
        data.put("subcategory", "General");
        data.put("branch_id", "11");
        data.put("unit_code", "PCS");
        data.put("purchase_price", "100");
        data.put("selling_price", "120");
        data.put("wholesale_price", "110");
        data.put("opening_stock_quantity", "1");
        data.put("product_state", "NEW");
        return data;
    }

    private Set<String> codes(ParsedProductImportRow row) {
        return row.getErrors().stream().map(ProductImportErrorResponse::code).collect(java.util.stream.Collectors.toSet());
    }
}
