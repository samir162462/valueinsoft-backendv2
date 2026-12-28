package com.example.valueinsoftbackend.Model.InventoryDraft;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

public final class InventoryDraftModels {
    private InventoryDraftModels() {
    }

    // Spring MVC reads with Jackson 3, while the existing draft service hashes
    // and persists Jackson 2 trees. Keep that conversion at the HTTP boundary.
    public static final class PayloadReader extends tools.jackson.databind.ValueDeserializer<JsonNode> {
        private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
                new com.fasterxml.jackson.databind.ObjectMapper();

        @Override
        public JsonNode deserialize(tools.jackson.core.JsonParser parser,
                                    tools.jackson.databind.DeserializationContext context) {
            return MAPPER.valueToTree(context.readValue(parser, Object.class));
        }
    }

    public record CreateRequest(
            @Positive int companyId,
            @Positive int branchId,
            @NotNull InventoryDraftKind draftKind,
            @NotNull @tools.jackson.databind.annotation.JsonDeserialize(using = PayloadReader.class) JsonNode payload,
            @NotBlank @Size(max = 160) String idempotencyKey) {
    }

    public record UpdateRequest(
            @PositiveOrZero long expectedVersion,
            @NotNull @tools.jackson.databind.annotation.JsonDeserialize(using = PayloadReader.class) JsonNode payload,
            @NotBlank @Size(max = 160) String idempotencyKey) {
    }

    public record CommandRequest(
            @PositiveOrZero long expectedVersion,
            @NotBlank @Size(max = 160) String idempotencyKey,
            @Size(max = 500) String reason) {
    }

    public record RejectRequest(
            @PositiveOrZero long expectedVersion,
            @NotBlank @Size(max = 160) String idempotencyKey,
            @NotBlank @Size(max = 500) String reason) {
    }

    public record DraftResponse(
            long draftId,
            String draftNumber,
            InventoryDraftKind draftKind,
            InventoryDraftStatus status,
            int companyId,
            int branchId,
            int payloadSchemaVersion,
            Object payload,
            String payloadHash,
            String workflowMode,
            int makerUserId,
            String makerName,
            Integer submittedByUserId,
            String submittedByName,
            OffsetDateTime submittedAt,
            Integer approvedByUserId,
            String approvedByName,
            OffsetDateTime approvedAt,
            Integer rejectedByUserId,
            String rejectedByName,
            OffsetDateTime rejectedAt,
            String rejectionReason,
            OffsetDateTime completedAt,
            Object completionSnapshot,
            Object resultPayload,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            long version,
            BigDecimal totalValue,
            boolean ownDraft,
            Set<String> allowedActions) {
    }

    public record DraftSummary(
            long draftId,
            String draftNumber,
            InventoryDraftKind draftKind,
            InventoryDraftStatus status,
            int companyId,
            int branchId,
            int makerUserId,
            String makerName,
            OffsetDateTime submittedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            long version,
            BigDecimal totalValue,
            String productName,
            Integer decisionByUserId,
            String decisionByName,
            OffsetDateTime decisionAt,
            String decisionReason,
            boolean ownDraft,
            Set<String> allowedActions) {
    }

    public record PageResponse(
            List<DraftSummary> items,
            int page,
            int size,
            long totalElements,
            int totalPages) {
    }

    public record ApprovalCounts(
            long pending,
            long aged,
            BigDecimal totalValue,
            int oldestAgeHours,
            int eligibleCheckerCount) {
    }

    public record ActivityResponse(
            long activityId,
            String eventType,
            InventoryDraftStatus fromStatus,
            InventoryDraftStatus toStatus,
            int actorUserId,
            String actorName,
            String reason,
            Object metadata,
            OffsetDateTime createdAt) {
    }

    public record PolicyResponse(
            int companyId,
            int branchId,
            String workflowMode,
            long version,
            int eligibleCheckerCount) {
    }

    public record PolicyUpdateRequest(
            @NotBlank String workflowMode,
            @PositiveOrZero long expectedVersion,
            @NotBlank @Size(max = 500) String reason) {
    }
}
