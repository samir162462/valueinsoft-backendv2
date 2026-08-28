package com.example.valueinsoftbackend.Model.InventoryOperation;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class InventoryOperationModels {

    private InventoryOperationModels() {
    }

    public record LineRequest(
            @Positive long productId,
            InventoryQuantityDirection direction,
            @NotNull @DecimalMin("0.000001") BigDecimal requestedQuantity,
            @Size(max = 20) String uomCode,
            @Size(max = 80) String reasonCode,
            Map<String, Object> metadata
    ) {
    }

    public record AttachmentRequest(
            @Size(max = 24) String attachmentType,
            @NotBlank @Size(max = 255) String fileName,
            @NotBlank String fileUrl,
            @Size(max = 120) String mimeType
    ) {
    }

    public record CreateRequest(
            @Positive int companyId,
            @Positive int branchId,
            @NotNull InventoryDocumentType documentType,
            @Positive Integer sourceBranchId,
            @Positive Integer destinationBranchId,
            LocalDate documentDate,
            @Size(max = 24) String partyType,
            @Positive Long partyId,
            @Pattern(regexp = "^[A-Za-z]{3}$") String currencyCode,
            @Size(max = 2000) String notes,
            @NotBlank @Size(max = 160) String idempotencyKey,
            @NotEmpty @Size(max = 500) List<@Valid LineRequest> lines,
            @Size(max = 50) List<@Valid AttachmentRequest> attachments
    ) {
    }

    public record TransitionRequest(
            @NotNull @PositiveOrZero Long expectedVersion,
            @NotBlank @Size(max = 160) String idempotencyKey,
            @Size(max = 500) String reason
    ) {
    }

    public record CompletionLineRequest(
            @Positive long documentLineId,
            @NotNull @PositiveOrZero BigDecimal quantity
    ) {
    }

    public record CompleteRequest(
            @NotNull @PositiveOrZero Long expectedVersion,
            @NotBlank @Size(max = 160) String idempotencyKey,
            boolean createBackorder,
            @NotEmpty @Size(max = 500) List<@Valid CompletionLineRequest> lines
    ) {
    }

    public record LineResponse(
            long lineId,
            int lineNumber,
            long productId,
            String productName,
            String sku,
            String trackingType,
            InventoryQuantityDirection direction,
            String uomCode,
            BigDecimal requestedQuantity,
            BigDecimal processedQuantity,
            BigDecimal remainingQuantity,
            BigDecimal unitCost,
            String reasonCode,
            Long sourceDocumentLineId,
            JsonNode metadata,
            long version
    ) {
    }

    public record AttachmentResponse(
            long attachmentId,
            String attachmentType,
            String fileName,
            String downloadUrl,
            String contentType,
            String uploadedBy,
            OffsetDateTime uploadedAt
    ) {
    }

    public record ActivityResponse(
            long activityId,
            String eventType,
            InventoryDocumentStatus fromStatus,
            InventoryDocumentStatus toStatus,
            String actorName,
            String reason,
            JsonNode metadata,
            OffsetDateTime createdAt
    ) {
    }

    public record SummaryResponse(
            long documentId,
            String documentNumber,
            InventoryDocumentType documentType,
            InventoryDocumentStatus status,
            boolean approvalRequired,
            int companyId,
            int branchId,
            Integer sourceBranchId,
            Integer destinationBranchId,
            LocalDate documentDate,
            String partyType,
            Long partyId,
            String partyName,
            int totalLines,
            BigDecimal requestedQuantity,
            BigDecimal processedQuantity,
            BigDecimal remainingQuantity,
            String currencyCode,
            BigDecimal totalValue,
            String notes,
            String createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            Long backorderOfDocumentId,
            Long backorderDocumentId,
            Long reversalOfDocumentId,
            Long reversalDocumentId,
            long version,
            Set<InventoryOperationAction> allowedActions
    ) {
        public SummaryResponse withAllowedActions(Set<InventoryOperationAction> actions) {
            return new SummaryResponse(
                    documentId, documentNumber, documentType, status, approvalRequired,
                    companyId, branchId, sourceBranchId, destinationBranchId, documentDate,
                    partyType, partyId, partyName, totalLines, requestedQuantity,
                    processedQuantity, remainingQuantity, currencyCode, totalValue, notes,
                    createdBy, createdAt, updatedAt, backorderOfDocumentId,
                    backorderDocumentId, reversalOfDocumentId, reversalDocumentId,
                    version, actions
            );
        }
    }

    public record DetailResponse(
            long documentId,
            String documentNumber,
            InventoryDocumentType documentType,
            InventoryDocumentStatus status,
            boolean approvalRequired,
            int companyId,
            int branchId,
            Integer sourceBranchId,
            Integer destinationBranchId,
            LocalDate documentDate,
            String partyType,
            Long partyId,
            String partyName,
            int totalLines,
            BigDecimal requestedQuantity,
            BigDecimal processedQuantity,
            BigDecimal remainingQuantity,
            String currencyCode,
            BigDecimal totalValue,
            String notes,
            String createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            Long backorderOfDocumentId,
            Long backorderDocumentId,
            Long reversalOfDocumentId,
            Long reversalDocumentId,
            long version,
            Set<InventoryOperationAction> allowedActions,
            List<LineResponse> lines,
            List<AttachmentResponse> attachments
    ) {
        public static DetailResponse from(SummaryResponse summary,
                                          List<LineResponse> lines,
                                          List<AttachmentResponse> attachments) {
            return new DetailResponse(
                    summary.documentId(), summary.documentNumber(), summary.documentType(),
                    summary.status(), summary.approvalRequired(), summary.companyId(),
                    summary.branchId(), summary.sourceBranchId(), summary.destinationBranchId(),
                    summary.documentDate(), summary.partyType(), summary.partyId(),
                    summary.partyName(), summary.totalLines(), summary.requestedQuantity(),
                    summary.processedQuantity(), summary.remainingQuantity(),
                    summary.currencyCode(), summary.totalValue(), summary.notes(),
                    summary.createdBy(), summary.createdAt(), summary.updatedAt(),
                    summary.backorderOfDocumentId(), summary.backorderDocumentId(),
                    summary.reversalOfDocumentId(), summary.reversalDocumentId(),
                    summary.version(), summary.allowedActions(), lines, attachments
            );
        }
    }

    public record PageResponse(
            List<SummaryResponse> items,
            int page,
            int size,
            long totalElements,
            int totalPages
    ) {
    }
}
