package com.example.valueinsoftbackend.Service.product;

import com.example.valueinsoftbackend.DatabaseRequests.InventoryImport.ProductImportRepository;
import com.example.valueinsoftbackend.Service.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class ProductImportFileStorageServiceTest {

    @Test
    void originalCsvUsesStreamingStorageContract() {
        StorageService storage = mock(StorageService.class);
        ProductImportRepository repository = mock(ProductImportRepository.class);
        ProductImportFileStorageService service = new ProductImportFileStorageService(storage, repository);
        byte[] content = "sku,name\n1,Phone\n".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile(
                "file", "products.csv", "text/csv", content);

        service.storeOriginalCsv(7, 11, 19L, file);

        verify(storage).uploadFile(anyString(), any(InputStream.class), eq((long) content.length), eq("text/csv"));
        verify(storage, never()).uploadFile(anyString(), any(byte[].class), anyString());
        verify(repository).updateOriginalFileStorage(
                eq(7), eq(19L), anyString(), eq((long) content.length), eq("text/csv"));
    }

    @Test
    void errorReportPathUsesStreamingStorageContract() throws Exception {
        StorageService storage = mock(StorageService.class);
        ProductImportRepository repository = mock(ProductImportRepository.class);
        ProductImportFileStorageService service = new ProductImportFileStorageService(storage, repository);
        Path report = Files.createTempFile("product-import-errors-test-", ".csv");
        try {
            byte[] content = "row_number,status\r\n2,INVALID\r\n".getBytes(StandardCharsets.UTF_8);
            Files.write(report, content);

            service.storeErrorReportCsv(7, 11, 19L, report);

            verify(storage).uploadFile(anyString(), any(InputStream.class), eq((long) content.length),
                    eq("text/csv; charset=UTF-8"));
            verify(storage, never()).uploadFile(anyString(), any(byte[].class), anyString());
            verify(repository).updateErrorReportStorage(eq(7), eq(19L), anyString(), eq((long) content.length));
        } finally {
            Files.deleteIfExists(report);
        }
    }
}
