package com.example.valueinsoftbackend.Model.Inventory;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.sql.Timestamp;
import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProductUnit {
    private long productUnitId;
    private long companyId;
    private long branchId;
    private long productId;
    private TrackingType trackingType;
    private String unitIdentifier;
    private String imei;
    private String serialNumber;
    private ProductUnitStatus status;
    private String conditionCode;
    private String conditionNotes;
    private BigDecimal acquisitionCost;
    private Long supplierId;
    private String sourcePartyType;
    private Long sourceClientId;
    private String purchaseReferenceType;
    private String purchaseReferenceId;
    private Long purchaseLineId;
    private Long saleOrderId;
    private Long saleOrderDetailId;
    private Long customerId;
    private Long currentTransferId;
    private Timestamp receivedAt;
    private Timestamp soldAt;
    private Timestamp returnedAt;
    private Timestamp statusUpdatedAt;
    private Timestamp createdAt;
    private Timestamp updatedAt;
    private long version;
    private String templateKeyOverride;
    private JsonNode attributeOverrides;
    private String templateOverrideUpdatedBy;
    private Timestamp templateOverrideUpdatedAt;
}
