package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.CreateReceipt;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingTopUpReceipts.ReceiptSnapshot;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayReceiptResponse;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Service.StorageService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class BillingInstaPayReceiptService {

    private static final long MAX_RECEIPT_BYTES = 5L * 1024L * 1024L;
    private static final String CURRENCY = "EGP";

    private final DbBillingTopUpReceipts receipts;
    private final DbBillingWriteModels billingWrites;
    private final DbCompany dbCompany;
    private final DbCompanySubscriptionOperations companyOperations;
    private final BillingAccountService billingAccountService;
    private final AuthorizationService authorizationService;
    private final StorageService storageService;
    private final ObjectMapper objectMapper;
    private final BillingInstaPayMetrics metrics;

    public BillingInstaPayReceiptService(DbBillingTopUpReceipts receipts,
                                         DbBillingWriteModels billingWrites,
                                         DbCompany dbCompany,
                                         DbCompanySubscriptionOperations companyOperations,
                                         BillingAccountService billingAccountService,
                                         AuthorizationService authorizationService,
                                         StorageService storageService,
                                         ObjectMapper objectMapper,
                                         BillingInstaPayMetrics metrics) {
        this.receipts = receipts;
        this.billingWrites = billingWrites;
        this.dbCompany = dbCompany;
        this.companyOperations = companyOperations;
        this.billingAccountService = billingAccountService;
        this.authorizationService = authorizationService;
        this.storageService = storageService;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    @Transactional
    public BillingInstaPayReceiptResponse submit(String authenticatedName,
                                                 int companyId,
                                                 int branchId,
                                                 BigDecimal expectedAmount,
                                                 BigDecimal extractedAmount,
                                                 BigDecimal ocrConfidence,
                                                 String receiptReference,
                                                 String idempotencyKey,
                                                 String note,
                                                 MultipartFile file) {
        authorizationService.assertAuthenticatedCapability(
                authenticatedName, companyId, branchId, "company.settings.edit");
        if (!companyOperations.branchBelongsToCompany(companyId, branchId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_TOPUP_BRANCH_INVALID",
                    "Checkout branch does not belong to this company");
        }

        BigDecimal safeExpectedAmount = positiveMoney(expectedAmount, "BILLING_TOPUP_AMOUNT_INVALID");
        BigDecimal safeExtractedAmount = extractedAmount == null
                ? null
                : positiveMoney(extractedAmount, "BILLING_TOPUP_EXTRACTED_AMOUNT_INVALID");
        BigDecimal safeConfidence = normalizeConfidence(ocrConfidence);
        String safeReference = optionalText(receiptReference, 128);
        String safeNote = optionalText(note, 500);
        String safeIdempotencyKey = requiredText(idempotencyKey, 128,
                "BILLING_IDEMPOTENCY_KEY_REQUIRED", "idempotencyKey is required");
        ValidatedFile safeFile = validateFile(file);
        String fileHash = sha256(file);
        ReceiptSnapshot existing = receipts.findByIdempotencyKey(companyId, safeIdempotencyKey);
        if (existing != null) {
            if (existing.branchId() != branchId
                    || existing.expectedAmount().compareTo(safeExpectedAmount) != 0
                    || !existing.fileSha256().equals(fileHash)) {
                throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_IDEMPOTENCY_CONFLICT",
                        "Idempotency key was already used with different receipt data");
            }
            metrics.receiptSubmitted(existing.ocrStatus(), true);
            return response(existing, true);
        }
        if (receipts.fileHashExists(fileHash)) {
            throw new ApiException(HttpStatus.CONFLICT, "BILLING_INSTAPAY_RECEIPT_ALREADY_USED",
                    "This receipt screenshot has already been submitted");
        }

        Company company = dbCompany.getCompanyById(companyId);
        if (company == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND", "Company not found");
        }
        long billingAccountId = billingAccountService.ensureBillingAccount(company);
        String ocrStatus = ocrStatus(safeExpectedAmount, safeExtractedAmount);
        String fileKey = String.format(Locale.ROOT, "billing/instapay/%d/%s.%s",
                companyId, UUID.randomUUID(), safeFile.extension());

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("source", "instapay_receipt");
        evidence.put("companyId", companyId);
        evidence.put("branchId", branchId);
        evidence.put("ocrStatus", ocrStatus);
        evidence.put("ocrConfidence", safeConfidence);
        evidence.put("fileSha256", fileHash);

        long invoiceId = billingWrites.createInvoice(
                billingAccountId,
                "INSTAPAY-TOPUP-" + companyId + "-" + System.currentTimeMillis(),
                "open",
                CURRENCY,
                safeExpectedAmount,
                safeExpectedAmount,
                safeExpectedAmount,
                new Timestamp(System.currentTimeMillis()),
                BillingBalanceTopUpService.TOP_UP_SOURCE_TYPE,
                safeIdempotencyKey,
                json(evidence)
        );

        long paymentAttemptId = billingWrites.createPaymentAttempt(
                invoiceId,
                companyId,
                branchId,
                safeIdempotencyKey,
                "INSTAPAY",
                "INSTAPAY-" + invoiceId,
                "PENDING_RECONCILIATION",
                safeExpectedAmount,
                CURRENCY,
                safeReference,
                json(Map.of("source", "instapay_receipt", "ocrStatus", ocrStatus)),
                "{}",
                json(evidence)
        );

        ReceiptSnapshot created = receipts.create(new CreateReceipt(
                companyId,
                branchId,
                billingAccountId,
                invoiceId,
                paymentAttemptId,
                safeExpectedAmount,
                safeExtractedAmount,
                CURRENCY,
                ocrStatus,
                safeConfidence,
                "tesseract.js-client",
                safeReference,
                fileKey,
                safeFile.fileName(),
                safeFile.contentType(),
                file.getSize(),
                fileHash,
                safeIdempotencyKey,
                safeNote,
                authenticatedName
        ));

        try (InputStream input = file.getInputStream()) {
            storageService.uploadFile(fileKey, input, file.getSize(), safeFile.contentType());
        } catch (IOException error) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "BILLING_INSTAPAY_RECEIPT_STORAGE_FAILED",
                    "Could not store the receipt screenshot");
        }
        metrics.receiptSubmitted(created.ocrStatus(), false);
        return response(created, false);
    }

    private BillingInstaPayReceiptResponse response(ReceiptSnapshot receipt, boolean replay) {
        return new BillingInstaPayReceiptResponse(
                receipt.receiptId(),
                receipt.companyId(),
                receipt.branchId(),
                receipt.billingInvoiceId(),
                receipt.billingPaymentAttemptId(),
                receipt.expectedAmount(),
                receipt.extractedAmount(),
                receipt.currencyCode(),
                receipt.ocrStatus(),
                receipt.ocrConfidence(),
                receipt.receiptReference(),
                receipt.reconciliationStatus(),
                replay,
                receipt.submittedAt()
        );
    }

    private ValidatedFile validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_RECEIPT_REQUIRED",
                    "An InstaPay receipt screenshot is required");
        }
        if (file.getSize() > MAX_RECEIPT_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_RECEIPT_TOO_LARGE",
                    "Receipt screenshot cannot exceed 5MB");
        }
        try {
            DetectedImage image = detectImage(file);
            validateImageDimensions(file);
            String fileName = safeFileName(file.getOriginalFilename(), image.extension());
            return new ValidatedFile(image.contentType(), image.extension(), fileName);
        } catch (IOException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_RECEIPT_READ_FAILED",
                    "Could not read the receipt screenshot");
        }
    }

    private DetectedImage detectImage(MultipartFile file) throws IOException {
        byte[] bytes = new byte[8];
        int length;
        try (InputStream input = file.getInputStream()) {
            length = input.readNBytes(bytes, 0, bytes.length);
        }
        if (length >= 8
                && (bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47
                && bytes[4] == 0x0d && bytes[5] == 0x0a && bytes[6] == 0x1a && bytes[7] == 0x0a) {
            return new DetectedImage("image/png", "png");
        }
        if (length >= 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return new DetectedImage("image/jpeg", "jpg");
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_RECEIPT_TYPE_INVALID",
                "Only genuine PNG or JPEG screenshots are allowed");
    }

    private void validateImageDimensions(MultipartFile file) {
        try (InputStream source = file.getInputStream();
             ImageInputStream input = ImageIO.createImageInputStream(source)) {
            if (input == null) throw invalidImage();
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalidImage();
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                long pixels = (long) width * height;
                if (width < 200 || height < 200 || pixels > 25_000_000L) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_RECEIPT_DIMENSIONS_INVALID",
                            "Receipt screenshot dimensions must be at least 200x200 and no more than 25 megapixels");
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException error) {
            throw invalidImage();
        }
    }

    private ApiException invalidImage() {
        return new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_RECEIPT_IMAGE_INVALID",
                "Receipt screenshot is not a decodable image");
    }

    private String safeFileName(String originalName, String extension) {
        String name = originalName == null ? "instapay-receipt." + extension : originalName;
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isBlank()) name = "instapay-receipt." + extension;
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    private String sha256(MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        } catch (IOException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_RECEIPT_READ_FAILED",
                    "Could not read the receipt screenshot");
        }
    }

    private String ocrStatus(BigDecimal expected, BigDecimal extracted) {
        if (extracted == null) return "AMOUNT_UNREADABLE";
        return expected.compareTo(extracted) == 0 ? "AMOUNT_MATCHED" : "AMOUNT_MISMATCH";
    }

    private BigDecimal positiveMoney(BigDecimal value, String errorCode) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "Amount must be greater than zero");
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal normalizeConfidence(BigDecimal value) {
        if (value == null) return null;
        if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_OCR_CONFIDENCE_INVALID",
                    "OCR confidence must be between 0 and 100");
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private String requiredText(String value, int maxLength, String code, String message) {
        String result = optionalText(value, maxLength);
        if (result == null) throw new ApiException(HttpStatus.BAD_REQUEST, code, message);
        return result;
    }

    private String optionalText(String value, int maxLength) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (result.length() > maxLength) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_INSTAPAY_FIELD_TOO_LONG",
                    "Submitted receipt metadata is too long");
        }
        return result;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize billing receipt metadata", error);
        }
    }

    private record DetectedImage(String contentType, String extension) {
    }

    private record ValidatedFile(String contentType, String extension, String fileName) {
    }
}
