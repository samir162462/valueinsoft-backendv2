package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayReceiptResponse;
import com.example.valueinsoftbackend.Service.billing.BillingInstaPayReceiptService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A customer uploading a bank-transfer receipt to top up their account — money in.
 *
 * Two things are worth holding still. The replay status, because a double-submitted receipt
 * must return 200 rather than minting a second credit for one transfer. And the argument
 * order, because the service takes ten positional parameters of which three consecutive ones
 * are `BigDecimal` (expected, extracted, confidence) and three consecutive ones are `String`
 * (reference, idempotency key, note). Any transposition inside those runs compiles cleanly
 * and type-checks; swapping the idempotency key with the free-text note would disable dedup
 * on a money endpoint without a single warning.
 */
class CompanySubscriptionTopUpControllerTest {

    private static final int COMPANY_ID = 1074;
    private static final int BRANCH_ID = 7;

    private BillingInstaPayReceiptService instaPayReceiptService;
    private CompanySubscriptionTopUpController controller;

    private final Principal principal = () -> "company.owner";
    private final MultipartFile file =
            new MockMultipartFile("file", "receipt.png", "image/png", new byte[]{1, 2, 3});

    @BeforeEach
    void setUp() {
        instaPayReceiptService = mock(BillingInstaPayReceiptService.class);
        controller = new CompanySubscriptionTopUpController(instaPayReceiptService);
        when(instaPayReceiptService.submit(anyString(), anyInt(), anyInt(), any(), any(), any(),
                any(), anyString(), any(), any())).thenReturn(response(false));
    }

    private ResponseEntity<BillingInstaPayReceiptResponse> submit() {
        return controller.submitInstaPayReceipt(
                principal,
                COMPANY_ID,
                BRANCH_ID,
                new BigDecimal("250.00"),
                new BigDecimal("249.50"),
                new BigDecimal("0.93"),
                "REF-9001",
                "idem-abc-123",
                "Transfer from Bank X",
                file);
    }

    @Test
    void returnsCreatedForANewReceipt() {
        assertEquals(HttpStatus.CREATED, submit().getStatusCode());
    }

    @Test
    void returnsOkForAReplayedReceipt() {
        when(instaPayReceiptService.submit(anyString(), anyInt(), anyInt(), any(), any(), any(),
                any(), anyString(), any(), any())).thenReturn(response(true));

        // The customer re-submitting the same receipt must not be credited twice for one
        // bank transfer.
        assertEquals(HttpStatus.OK, submit().getStatusCode());
    }

    @Test
    void returnsTheServiceResponseUnchanged() {
        BillingInstaPayReceiptResponse expected = response(false);
        when(instaPayReceiptService.submit(anyString(), anyInt(), anyInt(), any(), any(), any(),
                any(), anyString(), any(), any())).thenReturn(expected);

        assertSame(expected, submit().getBody());
    }

    @Test
    void attributesTheSubmissionToTheAuthenticatedUser() {
        submit();

        verify(instaPayReceiptService).submit(
                eq("company.owner"), anyInt(), anyInt(), any(), any(), any(), any(), anyString(), any(), any());
    }

    @Test
    void forwardsEveryArgumentInItsOwnPosition() {
        submit();

        // Written out in full rather than with matchers, because the point of this test is
        // that no two parameters have swapped places.
        verify(instaPayReceiptService).submit(
                "company.owner",
                COMPANY_ID,
                BRANCH_ID,
                new BigDecimal("250.00"),
                new BigDecimal("249.50"),
                new BigDecimal("0.93"),
                "REF-9001",
                "idem-abc-123",
                "Transfer from Bank X",
                file);
    }

    @Test
    void toleratesTheOptionalFieldsBeingAbsent() {
        // extractedAmount, ocrConfidence, receiptReference and note are all optional on the
        // request; only the expected amount, the idempotency key and the file are required.
        controller.submitInstaPayReceipt(
                principal, COMPANY_ID, BRANCH_ID,
                new BigDecimal("250.00"), null, null, null,
                "idem-abc-123", null, file);

        verify(instaPayReceiptService).submit(
                "company.owner", COMPANY_ID, BRANCH_ID,
                new BigDecimal("250.00"), null, null, null,
                "idem-abc-123", null, file);
    }

    private BillingInstaPayReceiptResponse response(boolean idempotentReplay) {
        return new BillingInstaPayReceiptResponse(
                9001L, COMPANY_ID, BRANCH_ID, 200L, 300L,
                new BigDecimal("250.00"), new BigDecimal("249.50"), "EGP",
                "COMPLETED", new BigDecimal("0.93"), "REF-9001", "PENDING_REVIEW",
                idempotentReplay, Instant.parse("2026-08-30T10:00:00Z"));
    }
}
