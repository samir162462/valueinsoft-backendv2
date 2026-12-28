package com.example.valueinsoftbackend.Service.openitems;

import com.example.valueinsoftbackend.DatabaseRequests.DbApOpenItem;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.OpenItems.OpenItemsReadModels;
import com.example.valueinsoftbackend.Model.OpenItems.OpenItemsWriteModels;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ApOpenItemService {

    private final DbApOpenItem repository;
    private final com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService financePosting;

    public ApOpenItemService(DbApOpenItem repository,
                             com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService financePosting) {
        this.repository = repository;
        this.financePosting = financePosting;
    }

    public String companyCurrency(int companyId) {
        return repository.getCompanyCurrency(companyId);
    }

    public BigDecimal purchaseRemaining(int companyId, int branchId, int supplierId, long sourceId) {
        return repository.getPurchaseRemaining(companyId, branchId, supplierId, sourceId);
    }

    @Transactional
    public long createPurchaseOpenItem(int companyId, int branchId, int supplierId, long stockLedgerId,
                                       BigDecimal remaining, java.time.LocalDateTime receiptTime,
                                       String receiptIdempotencyKey, String actor) {
        if (remaining.signum() <= 0) return 0;
        int terms = repository.getSupplierPaymentTermsDays(companyId, branchId, supplierId);
        return repository.createOpenItem(companyId, branchId, supplierId, "PURCHASE", stockLedgerId,
                "PURCHASE-" + stockLedgerId, receiptTime, receiptTime.plusDays(terms), companyCurrency(companyId),
                remaining, "purchase:" + normalizedKey(receiptIdempotencyKey) + ":" + stockLedgerId, actor);
    }

    @Transactional
    public OpenItemsWriteModels.AllocationResult allocateReceipt(int companyId, int branchId, int supplierId,
                                                                  int receiptId,
                                                                  OpenItemsWriteModels.AllocationCommand command,
                                                                  String actor) {
        OpenItemsReadModels.ReceiptLock receipt = repository.findReceiptForUpdate(companyId, receiptId);
        requireSource(receipt.status(), receipt.branchId(), receipt.partyId(), branchId, supplierId);
        BigDecimal available = receipt.amount().subtract(repository.sumActiveAllocationsForReceipt(companyId, receiptId));
        return allocate(companyId, branchId, supplierId, receiptId, null, receiptId, command,
                available, command.currencyCode(), actor, null);
    }

    @Transactional
    public OpenItemsWriteModels.AllocationResult applyDebitNote(int companyId, int branchId, int supplierId,
                                                                 long debitNoteId,
                                                                 OpenItemsWriteModels.AllocationCommand command,
                                                                 String actor) {
        OpenItemsWriteModels.NoteLock note = repository.findDebitNoteForUpdate(companyId, debitNoteId);
        requireSource(note.status(), note.branchId(), note.partyId(), branchId, supplierId);
        if (!note.currencyCode().equalsIgnoreCase(command.currencyCode())) {
            fail("OPEN_ITEMS_CURRENCY_MISMATCH", "Debit note currency does not match the allocation currency");
        }
        return allocate(companyId, branchId, supplierId, null, debitNoteId, debitNoteId, command,
                note.unappliedAmount(), note.currencyCode(), actor, note);
    }

    private OpenItemsWriteModels.AllocationResult allocate(int companyId, int branchId, int supplierId,
                                                            Integer receiptId, Long noteId, long sourceId,
                                                            OpenItemsWriteModels.AllocationCommand command,
                                                            BigDecimal available, String currencyCode, String actor,
                                                            OpenItemsWriteModels.NoteLock note) {
        String sourceKind = receiptId == null ? "note" : "receipt";
        String prefix = "ap:" + hash(companyId + ":" + sourceKind + ":" + sourceId + ":"
                + normalizedKey(command.idempotencyKey())) + ":";
        List<OpenItemsWriteModels.AllocationRow> replay = repository.findAllocationsByPrefix(companyId, prefix);
        if (!replay.isEmpty()) {
            BigDecimal replayAmount = replay.stream().map(OpenItemsWriteModels.AllocationRow::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return result(sourceId, replayAmount, available, replay, true);
        }
        if (available.signum() <= 0) fail("OPEN_ITEMS_SOURCE_EXHAUSTED", "Receipt or debit note has no unallocated amount");

        Map<Long, BigDecimal> requested = requested(command.allocations());
        List<OpenItemsReadModels.OpenItem> locked = requested.isEmpty()
                ? repository.findSettleableForUpdate(companyId, branchId, supplierId, currencyCode)
                : repository.findOpenItemsForUpdate(companyId, requested.keySet().stream().sorted().toList());
        List<Target> targets = buildTargets(locked, requested, available, companyId, branchId, supplierId, currencyCode);
        if (targets.isEmpty()) {
            if (requested.isEmpty()) {
                return new OpenItemsWriteModels.AllocationResult(sourceId, BigDecimal.ZERO, available, List.of(), false);
            }
            fail("OPEN_ITEMS_NO_SETTLEABLE_ITEMS", "No settleable open items were found");
        }

        ArrayList<OpenItemsWriteModels.AllocationRow> inserted = new ArrayList<>();
        BigDecimal allocated = BigDecimal.ZERO;
        for (Target target : targets) {
            // Keep the allocation currency byte-for-byte aligned with the locked open item.
            // This supports legacy currency casing while the service still validates identity
            // case-insensitively at the API boundary.
            String allocationCurrency = target.item.currencyCode();
            long allocationId = repository.insertAllocation(companyId, branchId, supplierId, receiptId, noteId,
                    target.item.openItemId(), target.amount, allocationCurrency, prefix + target.item.openItemId(), actor);
            BigDecimal settled = target.item.settledAmount().add(target.amount);
            BigDecimal remaining = target.item.remainingAmount().subtract(target.amount);
            repository.updateSettlement(companyId, target.item.openItemId(), settled, remaining,
                    remaining.signum() == 0 ? "SETTLED" : "PARTIALLY_SETTLED", actor);
            if (receiptId != null) repository.syncPurchaseBalance(target.item, remaining);
            else repository.syncPurchaseBalance(target.item, remaining, false);
            inserted.add(new OpenItemsWriteModels.AllocationRow(allocationId, receiptId, noteId,
                    target.item.openItemId(), branchId, supplierId, allocationCurrency, target.amount,
                    "POSTED", null, prefix + target.item.openItemId()));
            allocated = allocated.add(target.amount);
        }
        BigDecimal unallocated = available.subtract(allocated);
        if (note != null) {
            BigDecimal applied = note.appliedAmount().add(allocated);
            repository.updateDebitNoteApplication(companyId, note.noteId(), applied, unallocated,
                    unallocated.signum() == 0 ? "APPLIED" : "PARTIALLY_APPLIED", actor);
        }
        return result(sourceId, allocated, unallocated, inserted, false);
    }

    @Transactional
    public OpenItemsWriteModels.AllocationLine reverseAllocation(int companyId, int branchId, long allocationId,
                                                                  String idempotencyKey, String actor) {
        OpenItemsWriteModels.AllocationRow original = repository.findAllocationForUpdate(companyId, allocationId);
        checkBranch(branchId, original.branchId());
        if (!"POSTED".equals(original.status()) || original.reversalOfAllocationId() != null) {
            fail("OPEN_ITEMS_ALLOCATION_NOT_REVERSIBLE", "Only an active posted allocation can be reversed");
        }
        OpenItemsReadModels.OpenItem item = repository.findOpenItemsForUpdate(companyId,
                List.of(original.openItemId())).stream().findFirst().orElseThrow();
        OpenItemsWriteModels.NoteLock note = original.noteId() == null ? null
                : repository.findDebitNoteForUpdate(companyId, original.noteId());
        long reversalId = repository.insertAllocationReversal(companyId, original,
                "ap-reversal:" + hash(allocationId + ":" + normalizedKey(idempotencyKey)), actor);
        repository.markAllocationReversed(companyId, allocationId);
        BigDecimal settled = item.settledAmount().subtract(original.amount());
        BigDecimal remaining = item.remainingAmount().add(original.amount());
        repository.updateSettlement(companyId, item.openItemId(), settled, remaining,
                settled.signum() == 0 ? "OPEN" : "PARTIALLY_SETTLED", actor);
        if (original.receiptId() != null) repository.syncPurchaseBalance(item, remaining);
        else repository.syncPurchaseBalance(item, remaining, false);
        if (note != null) {
            BigDecimal applied = note.appliedAmount().subtract(original.amount());
            BigDecimal unapplied = note.unappliedAmount().add(original.amount());
            repository.updateDebitNoteApplication(companyId, note.noteId(), applied, unapplied,
                    applied.signum() == 0 ? "OPEN" : "PARTIALLY_APPLIED", actor);
        }
        return new OpenItemsWriteModels.AllocationLine(reversalId, original.openItemId(), original.amount(), "POSTED");
    }

    @Transactional
    public void reverseReceipt(int companyId, int branchId, int receiptId, String reason, String actor) {
        OpenItemsReadModels.ReceiptLock receipt = repository.findReceiptForUpdate(companyId, receiptId);
        checkBranch(branchId, receipt.branchId());
        if (!"POSTED".equals(receipt.status())) fail("OPEN_ITEMS_RECEIPT_NOT_REVERSIBLE", "Receipt is not posted");
        if (repository.countActiveAllocationsForReceipt(companyId, receiptId) != 0) {
            fail("OPEN_ITEMS_REVERSE_ALLOCATIONS_FIRST", "Reverse all active allocations before reversing the receipt");
        }
        repository.markReceiptReversed(companyId, receiptId);
        // GL reversal (Stage 4.2): supplier payments post as payment/supplier_payment with
        // sourceId "supplier-receipt-<srId>" (FinanceOperationalPostingService.enqueueSupplierPayment).
        // A null result means the receipt never posted to the GL (legacy) — subledger-only is complete.
        financePosting.enqueueSubledgerGlReversal(companyId, receipt.branchId(),
                "payment", "supplier_payment", "supplier-receipt-" + receiptId,
                "supplier-receipt-reversal-" + receiptId, reason, actor);
    }

    @Transactional
    public void reverseOpenItem(int companyId, int branchId, long openItemId, String actor) {
        OpenItemsReadModels.OpenItem item = repository.findOpenItemsForUpdate(companyId, List.of(openItemId))
                .stream().findFirst().orElseThrow();
        checkBranch(branchId, item.branchId());
        if (item.settledAmount().signum() != 0) {
            fail("OPEN_ITEMS_REVERSE_ALLOCATIONS_FIRST", "Reverse allocations before reversing the open item");
        }
        repository.reverseOpenItem(companyId, openItemId, actor);
    }

    private List<Target> buildTargets(List<OpenItemsReadModels.OpenItem> items, Map<Long, BigDecimal> requested,
                                      BigDecimal available, int companyId, int branchId, int partyId, String currency) {
        ArrayList<Target> result = new ArrayList<>();
        BigDecimal left = available;
        List<OpenItemsReadModels.OpenItem> ordered = requested.isEmpty() ? items
                : items.stream().sorted(Comparator.comparingLong(OpenItemsReadModels.OpenItem::openItemId)).toList();
        for (OpenItemsReadModels.OpenItem item : ordered) {
            validateItem(item, companyId, branchId, partyId, currency);
            BigDecimal amount = requested.isEmpty() ? left.min(item.remainingAmount()) : requested.get(item.openItemId());
            if (amount == null || amount.signum() <= 0) continue;
            if (amount.compareTo(item.remainingAmount()) > 0 || amount.compareTo(left) > 0) {
                fail("OPEN_ITEMS_OVER_ALLOCATION", "Allocation exceeds the source or open-item remaining amount");
            }
            result.add(new Target(item, amount));
            left = left.subtract(amount);
            if (left.signum() == 0) break;
        }
        if (!requested.isEmpty() && result.size() != requested.size()) {
            fail("OPEN_ITEMS_TARGET_NOT_FOUND", "One or more allocation targets are unavailable");
        }
        return result;
    }

    private void validateItem(OpenItemsReadModels.OpenItem item, int companyId, int branchId, int partyId, String currency) {
        if (item.companyId() != companyId || item.branchId() != branchId || item.partyId() != partyId
                || !item.currencyCode().equalsIgnoreCase(currency)
                || !("OPEN".equals(item.status()) || "PARTIALLY_SETTLED".equals(item.status()))) {
            fail("OPEN_ITEMS_TARGET_MISMATCH", "Open item does not match the requested party, branch, currency, or status");
        }
    }

    private static Map<Long, BigDecimal> requested(List<OpenItemsWriteModels.AllocationTarget> targets) {
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        if (targets == null) return result;
        for (OpenItemsWriteModels.AllocationTarget target : targets) {
            if (result.putIfAbsent(target.openItemId(), target.amount()) != null) {
                fail("OPEN_ITEMS_DUPLICATE_TARGET", "An open item may appear only once per allocation command");
            }
        }
        return result;
    }

    private static OpenItemsWriteModels.AllocationResult result(long sourceId, BigDecimal amount, BigDecimal available,
                                                                 List<OpenItemsWriteModels.AllocationRow> rows, boolean replay) {
        List<OpenItemsWriteModels.AllocationLine> lines = rows.stream()
                .map(row -> new OpenItemsWriteModels.AllocationLine(
                        row.allocationId(), row.openItemId(), row.amount(), row.status())).toList();
        return new OpenItemsWriteModels.AllocationResult(sourceId, amount, available, lines, replay);
    }

    private static void checkBranch(int expected, int actual) {
        if (expected != actual) fail("OPEN_ITEMS_BRANCH_MISMATCH", "Record does not belong to this branch");
    }

    private static void requireSource(String status, int sourceBranch, int sourceParty, int branchId, int partyId) {
        if (!"POSTED".equals(status) && !"OPEN".equals(status) && !"PARTIALLY_APPLIED".equals(status)) {
            fail("OPEN_ITEMS_SOURCE_NOT_POSTED", "Allocation source is not available");
        }
        if (sourceBranch != branchId || sourceParty != partyId) {
            fail("OPEN_ITEMS_SOURCE_MISMATCH", "Allocation source belongs to another branch or party");
        }
    }

    private static String normalizedKey(String key) { return key == null || key.isBlank() ? "auto" : key.trim(); }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void fail(String code, String message) {
        throw new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private record Target(OpenItemsReadModels.OpenItem item, BigDecimal amount) { }
}
