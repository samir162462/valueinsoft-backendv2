package com.example.valueinsoftbackend.Service.product;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryImport.ProductImportRepository;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportColumn;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportErrorReportRow;
import com.example.valueinsoftbackend.Model.InventoryImport.ProductImportErrorResponse;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductImportErrorReportServiceTest {

    @Test
    void writesRowsFromRepositoryCursorWithoutUsingListQuery() throws Exception {
        ProductImportRepository repository = mock(ProductImportRepository.class);
        ProductImportTemplateService template = mock(ProductImportTemplateService.class);
        when(repository.findBatch(7, 19L)).thenReturn(Map.of("branch_id", 11));
        when(template.columns()).thenReturn(List.of(
                new ProductImportColumn("product_name", true, ""),
                new ProductImportColumn("barcode", true, "")
        ));
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Consumer<ProductImportErrorReportRow> consumer = invocation.getArgument(2);
            consumer.accept(new ProductImportErrorReportRow(
                    2,
                    "INVALID",
                    Map.of("product_name", "=formula", "barcode", "12,34"),
                    List.of(new ProductImportErrorResponse(
                            "barcode", "BARCODE_INVALID", "Bad barcode", "ERROR", "12,34"))
            ));
            return null;
        }).when(repository).streamErrorReportRows(eq(7), eq(19L), any());

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        new ProductImportErrorReportService(repository, template)
                .writeErrorReportCsv(7, 11, 19L, output);

        assertEquals(
                "row_number,status,product_name,barcode,error_fields,error_codes,error_messages\r\n"
                        + "2,INVALID,'=formula,\"12,34\",barcode,BARCODE_INVALID,Bad barcode\r\n",
                output.toString(StandardCharsets.UTF_8)
        );
        verify(repository).streamErrorReportRows(eq(7), eq(19L), any());
    }
}
