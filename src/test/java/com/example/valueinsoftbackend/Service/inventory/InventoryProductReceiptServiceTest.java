package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbInventoryProductReceiptRepository;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbInventoryProductReceiptRepository.InventoryTemplateDefinition;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbInventoryProductUnitRepository;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbInventoryStockMovementRepository;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosProductCommandRepository;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Inventory.TrackingType;
import com.example.valueinsoftbackend.Model.Request.Inventory.SerializedUnitInput;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptDetailsRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptOperationMode;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptProductRequest;
import com.example.valueinsoftbackend.Model.Request.InventoryReceipt.ProductReceiptRequest;
import com.example.valueinsoftbackend.Service.CategoryService;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryProductReceiptServiceTest {

    @Test
    void invalidClassificationDoesNotCreateProductStockOrLedger() {
        ObjectMapper objectMapper = new ObjectMapper();
        DbInventoryProductReceiptRepository receiptRepository = mock(DbInventoryProductReceiptRepository.class);
        DbPosProductCommandRepository productCommandRepository = mock(DbPosProductCommandRepository.class);
        BranchTaxonomyResolver branchTaxonomyResolver = mock(BranchTaxonomyResolver.class);

        ProductReceiptRequest request = createRequest();
        when(receiptRepository.findIdempotencyForUpdate(anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(Optional.of(new DbInventoryProductReceiptRepository.IdempotencyRecord(
                        1L,
                        hashRequest(objectMapper, request),
                        "PENDING",
                        null,
                        "operation-1"
                )));
        when(branchTaxonomyResolver.resolveForProduct(anyInt(), anyInt(), any(ProductReceiptProductRequest.class)))
                .thenThrow(new ApiException(HttpStatus.BAD_REQUEST, "CLASSIFICATION_CATEGORY_INVALID", "Selected category does not belong to the selected group"));

        InventoryProductReceiptService service = new InventoryProductReceiptService(
                receiptRepository,
                productCommandRepository,
                mock(DbInventoryProductUnitRepository.class),
                mock(DbInventoryStockMovementRepository.class),
                mock(FinanceOperationalPostingService.class),
                mock(CategoryService.class),
                branchTaxonomyResolver,
                objectMapper);

        ApiException exception = assertThrows(ApiException.class, () -> service.receiveProduct("tester", request));

        assertEquals("CLASSIFICATION_CATEGORY_INVALID", exception.getCode());
        verify(productCommandRepository, never()).addProduct(any(), anyString(), anyInt());
        verify(receiptRepository, never()).increaseBranchStockBalance(anyInt(), anyInt(), anyLong(), anyInt());
        verify(receiptRepository, never()).insertReceiptLedger(
                anyInt(), anyInt(), anyLong(), anyInt(), anyInt(), any(), anyString(), any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void invalidImeiOnCreateAndReceiveDoesNotCreateProduct() {
        assertInvalidDevice("not-a-valid-imei", null, "IMEI_INVALID");
    }

    @Test
    void secondImeiMustBeValidAndDistinctBeforeProductCreation() {
        assertInvalidDevice("490154203237518", "356938035643808", "IMEI2_INVALID");
        assertInvalidDevice("490154203237518", "490154203237518", "SERIALIZED_UNIT_DUPLICATE_IN_REQUEST");
    }

    private void assertInvalidDevice(String primary, String secondary, String code) {
        ObjectMapper objectMapper = new ObjectMapper();
        DbInventoryProductReceiptRepository receiptRepository = mock(DbInventoryProductReceiptRepository.class);
        DbPosProductCommandRepository productCommandRepository = mock(DbPosProductCommandRepository.class);
        BranchTaxonomyResolver branchTaxonomyResolver = mock(BranchTaxonomyResolver.class);

        ProductReceiptRequest request = createRequest();
        request.getProduct().setTrackingType(TrackingType.IMEI);
        SerializedUnitInput unit = new SerializedUnitInput();
        unit.setImei(primary);
        unit.setImei2(secondary);
        request.setSerializedUnits(List.of(unit));

        when(receiptRepository.findIdempotencyForUpdate(anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(Optional.of(new DbInventoryProductReceiptRepository.IdempotencyRecord(
                        1L,
                        hashRequest(objectMapper, request),
                        "PENDING",
                        null,
                        "operation-1"
                )));
        when(receiptRepository.findActiveTemplate(anyInt(), anyString(), anyString()))
                .thenReturn(Optional.of(new InventoryTemplateDefinition(1L, "MOBILE", "mobile_device", true, false, false, false, true)));

        InventoryProductReceiptService service = new InventoryProductReceiptService(
                receiptRepository,
                productCommandRepository,
                mock(DbInventoryProductUnitRepository.class),
                mock(DbInventoryStockMovementRepository.class),
                mock(FinanceOperationalPostingService.class),
                mock(CategoryService.class),
                branchTaxonomyResolver,
                objectMapper);

        ApiException exception = assertThrows(ApiException.class, () -> service.receiveProduct("tester", request));

        assertEquals(code, exception.getCode());
        // The product row must never be inserted when serializedUnits validation fails -
        // validation now runs before productCommandRepository.addProduct is called.
        verify(productCommandRepository, never()).addProduct(any(), anyString(), anyInt());
        verify(receiptRepository, never()).increaseBranchStockBalance(anyInt(), anyInt(), anyLong(), anyInt());
    }

    @Test
    void invalidPerImeiTemplateDoesNotCreateProductOrUnit() {
        ObjectMapper objectMapper = new ObjectMapper();
        DbInventoryProductReceiptRepository receiptRepository = mock(DbInventoryProductReceiptRepository.class);
        DbPosProductCommandRepository productCommandRepository = mock(DbPosProductCommandRepository.class);
        DbInventoryProductUnitRepository productUnitRepository = mock(DbInventoryProductUnitRepository.class);
        BranchTaxonomyResolver branchTaxonomyResolver = mock(BranchTaxonomyResolver.class);

        ProductReceiptRequest request = createRequest();
        request.getProduct().setTrackingType(TrackingType.IMEI);
        SerializedUnitInput unit = new SerializedUnitInput(null, "490154203237518", null, "NEW");
        unit.setTemplateKeyOverride("inactive_or_cross_line_template");
        request.setSerializedUnits(List.of(unit));

        when(receiptRepository.findIdempotencyForUpdate(anyInt(), anyInt(), anyString(), anyString()))
                .thenReturn(Optional.of(new DbInventoryProductReceiptRepository.IdempotencyRecord(
                        1L,
                        hashRequest(objectMapper, request),
                        "PENDING",
                        null,
                        "operation-1"
                )));
        when(branchTaxonomyResolver.resolveForProduct(anyInt(), anyInt(), any(ProductReceiptProductRequest.class)))
                .thenReturn(new BranchTaxonomyResolver.ResolvedClassification(
                        "mobile", "Mobile devices", "iphone", "iPhone", "iphone_16", "iPhone 16", 2));
        when(receiptRepository.findActiveTemplate(1095, "MOBILE", "mobile_device"))
                .thenReturn(Optional.of(new InventoryTemplateDefinition(
                        1L, "MOBILE", "mobile_device", true, false, false, false, true)));
        when(receiptRepository.findActiveTemplate(1095, "MOBILE", "inactive_or_cross_line_template"))
                .thenReturn(Optional.empty());

        InventoryProductReceiptService service = new InventoryProductReceiptService(
                receiptRepository,
                productCommandRepository,
                productUnitRepository,
                mock(DbInventoryStockMovementRepository.class),
                mock(FinanceOperationalPostingService.class),
                mock(CategoryService.class),
                branchTaxonomyResolver,
                objectMapper);

        ApiException exception = assertThrows(ApiException.class, () -> service.receiveProduct("tester", request));

        assertEquals("SERIALIZED_UNIT_TEMPLATE_INVALID", exception.getCode());
        verify(productCommandRepository, never()).addProduct(any(), anyString(), anyInt());
        verify(productUnitRepository, never()).insertProductUnit(any());
    }

    private ProductReceiptRequest createRequest() {
        ProductReceiptProductRequest product = new ProductReceiptProductRequest();
        product.setProductName("iPhone 16 Pro");
        product.setBuyingPrice(BigDecimal.valueOf(10));
        product.setLowestPrice(BigDecimal.valueOf(12));
        product.setRetailPrice(BigDecimal.valueOf(15));
        product.setBusinessLineKey("MOBILE");
        product.setTemplateKey("mobile_device");

        ProductReceiptDetailsRequest receipt = new ProductReceiptDetailsRequest();
        receipt.setSupplierId(44);
        receipt.setQuantity(1);
        receipt.setUnitCost(BigDecimal.valueOf(10));
        receipt.setPaidAmount(BigDecimal.ZERO);
        receipt.setPaymentMethod("Cash");

        ProductReceiptRequest request = new ProductReceiptRequest();
        request.setCompanyId(1095);
        request.setBranchId(1074);
        request.setOperationMode(ProductReceiptOperationMode.CREATE_PRODUCT_AND_RECEIVE);
        request.setProduct(product);
        request.setReceipt(receipt);
        request.setIdempotencyKey("invalid-classification-test");
        return request;
    }

    private String hashRequest(ObjectMapper objectMapper, ProductReceiptRequest request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(objectMapper.writeValueAsString(request).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte value : hashed) {
                result.append(String.format("%02x", value));
            }
            return result.toString();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
