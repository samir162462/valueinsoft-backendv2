package com.example.valueinsoftbackend.Model.InventoryOperation;

public enum InventoryDocumentType {
    RECEIPT("REC", false, InventoryQuantityDirection.IN),
    DELIVERY("DEL", false, InventoryQuantityDirection.OUT),
    INTERNAL_TRANSFER("TRF", true, InventoryQuantityDirection.OUT),
    ADJUSTMENT("ADJ", true, null),
    COUNT_ADJUSTMENT("CNT", true, null),
    DAMAGE_SCRAP("DMG", true, InventoryQuantityDirection.OUT),
    SUPPLIER_RETURN("SRT", true, InventoryQuantityDirection.OUT),
    CUSTOMER_RETURN("CRT", false, InventoryQuantityDirection.IN);

    private final String numberPrefix;
    private final boolean approvalRequired;
    private final InventoryQuantityDirection defaultDirection;

    InventoryDocumentType(String numberPrefix,
                          boolean approvalRequired,
                          InventoryQuantityDirection defaultDirection) {
        this.numberPrefix = numberPrefix;
        this.approvalRequired = approvalRequired;
        this.defaultDirection = defaultDirection;
    }

    public String numberPrefix() {
        return numberPrefix;
    }

    public boolean approvalRequired() {
        return approvalRequired;
    }

    public InventoryQuantityDirection defaultDirection() {
        return defaultDirection;
    }
}
