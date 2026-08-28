package com.example.valueinsoftbackend.Model.Request.InventoryCatalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
public class InventoryCatalogProductSaveRequest {

    @NotNull
    @Positive
    private Integer companyId;

    @NotNull
    @Positive
    private Integer branchId;

    @Positive
    private Long expectedVersion;

    private String itemType = "PRODUCT";
    private String lifecycleStatus = "ACTIVE";

    @Size(max = 240)
    private String nameAr;

    @Size(max = 240)
    private String nameEn;

    private String descriptionAr;
    private String descriptionEn;

    @Size(max = 120)
    private String sku;

    private String trackingType = "QUANTITY";
    private String businessLineKey = "MOBILE";
    private String templateKey = "mobile_device";
    private String groupKey;
    private String categoryKey;
    private String subcategoryKey;
    private String groupName;
    private String categoryName;
    private String subcategoryName;
    private Long brandId;

    @Size(max = 160)
    private String brandName;

    private Long variantParentProductId;
    private Map<String, Object> variantAttributes = new LinkedHashMap<>();
    private Map<String, Object> customFields = new LinkedHashMap<>();
    private Map<String, Object> attributes = new LinkedHashMap<>();
    private String compositionType = "STANDARD";
    private Boolean trackInventory = true;
    private Boolean sellable = true;
    private Boolean purchasable = true;
    private String baseUomCode = "PCS";
    private Integer sellPrice = 0;
    private Integer lowestPrice = 0;
    private Integer buyPrice = 0;
    private String imageUrl;

    @Valid
    private List<UnitInput> units = new ArrayList<>();

    @Valid
    private List<BarcodeInput> barcodes = new ArrayList<>();

    @Valid
    private List<TagInput> tags = new ArrayList<>();

    @Valid
    private List<AttachmentInput> attachments = new ArrayList<>();

    @Valid
    private List<RelationInput> relations = new ArrayList<>();

    @Valid
    private List<ComponentInput> components = new ArrayList<>();

    @Valid
    @NotNull
    private AssortmentInput assortment = new AssortmentInput();

    @Data
    public static class UnitInput {
        private String uomCode;
        private String usageType = "BOTH";
        private BigDecimal factorToBase = BigDecimal.ONE;
        private BigDecimal salePrice;
        private BigDecimal purchasePrice;
        private Boolean defaultSale = false;
        private Boolean defaultPurchase = false;
        private Boolean active = true;
    }

    @Data
    public static class BarcodeInput {
        private String barcode;
        private String uomCode;
        private String barcodeType = "EAN13";
        private Boolean primary = false;
        private Boolean active = true;
    }

    @Data
    public static class TagInput {
        private String key;
        private String nameAr;
        private String nameEn;
        private String color;
    }

    @Data
    public static class AttachmentInput {
        private String type = "DOCUMENT";
        private String fileName;
        private String fileUrl;
        private String mimeType;
        private LocalDate expiresOn;
        private Boolean primary = false;
        private Integer sortOrder = 0;
    }

    @Data
    public static class RelationInput {
        @Positive
        private Long relatedProductId;
        private String type = "ALTERNATIVE";
        private Integer priority = 0;
        private String note;
    }

    @Data
    public static class ComponentInput {
        @Positive
        private Long componentProductId;
        private BigDecimal quantity = BigDecimal.ONE;
        private String uomCode;
        private Boolean optional = false;
        private Integer sortOrder = 0;
    }

    @Data
    public static class AssortmentInput {
        private Boolean active = true;
        private BigDecimal reorderLevel;
        private Integer defaultSupplierId;
    }
}
