package com.example.valueinsoftbackend.Service.product;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportColumn;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductImportCsvParserServiceTest {

    @Test
    void emitsAtMostFiveHundredRowsPerChunk() {
        ProductImportCsvParserService parser = parser(2_000);
        MockMultipartFile file = csvWithRows(1_201);
        List<Integer> chunkSizes = new ArrayList<>();
        AtomicInteger observedRows = new AtomicInteger();

        int total = parser.parseInChunks(file, 5_000, chunk -> {
            chunkSizes.add(chunk.size());
            observedRows.addAndGet(chunk.size());
        });

        assertEquals(1_201, total);
        assertEquals(1_201, observedRows.get());
        assertEquals(List.of(500, 500, 201), chunkSizes);
        assertTrue(chunkSizes.stream().allMatch(size -> size <= 500));
    }

    @Test
    void rowLimitFailsDuringPreflightBeforeAnyChunkIsDelivered() {
        ProductImportCsvParserService parser = parser(1_000);
        AtomicInteger callbacks = new AtomicInteger();

        ApiException failure = assertThrows(ApiException.class,
                () -> parser.parseInChunks(csvWithRows(1_001), 250,
                        ignored -> callbacks.incrementAndGet()));

        assertEquals("CSV_ROW_LIMIT_EXCEEDED", failure.getCode());
        assertEquals(0, callbacks.get());
    }

    @Test
    void malformedCsvFailsDuringPreflightBeforeAnyChunkIsDelivered() {
        ProductImportCsvParserService parser = parser(10);
        AtomicInteger callbacks = new AtomicInteger();
        MockMultipartFile file = new MockMultipartFile(
                "file", "products.csv", "text/csv",
                "product_name\n\"unclosed\n".getBytes(StandardCharsets.UTF_8));

        ApiException failure = assertThrows(ApiException.class,
                () -> parser.parseInChunks(file, 250, ignored -> callbacks.incrementAndGet()));

        assertEquals("CSV_QUOTE_UNCLOSED", failure.getCode());
        assertEquals(0, callbacks.get());
    }

    private ProductImportCsvParserService parser(int maxRows) {
        ProductImportTemplateService template = mock(ProductImportTemplateService.class);
        when(template.columns()).thenReturn(List.of(
                new ProductImportColumn("product_name", true, "")));
        return new ProductImportCsvParserService(template, maxRows, 2 * 1024 * 1024);
    }

    private MockMultipartFile csvWithRows(int rows) {
        StringBuilder csv = new StringBuilder("product_name\n");
        for (int index = 1; index <= rows; index++) {
            csv.append("Product ").append(index).append('\n');
        }
        return new MockMultipartFile(
                "file", "products.csv", "text/csv",
                csv.toString().getBytes(StandardCharsets.UTF_8));
    }
}
